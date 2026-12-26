// Load test of the checkout through the gateway. Start the shop first, then watch the Grafana dashboard
// "nanoMarket Overview & Checkout":
//   docker compose run --rm k6                                  # 20 virtual users, 45 seconds
//   docker compose run --rm -e VUS=15 -e DURATION=15s k6        # a short smoke run
//
// Two scenarios share the virtual users:
//   shoppers   - buy products with plenty of stock (200), sometimes order with an empty cart (422);
//   flash_sale - all its users order the same nearly sold-out product at the same moment. Each of them has passed
//                the availability check, so they race for the reservation: the losers get 409, and
//                stock_reservation_failed_total{reason="out_of_stock"} grows.
import http from 'k6/http';
import exec from 'k6/execution';
import { check, fail, sleep } from 'k6';
import { Counter } from 'k6/metrics';

const API = `${__ENV.BASE_URL || 'http://gateway-server:8072'}/api/v1`;
const VUS = Math.max(4, Number(__ENV.VUS || 20));
const DURATION = __ENV.DURATION || '45s';
const DURATION_SECONDS = toSeconds(DURATION);

const FLASH_VUS = Math.ceil(VUS / 2);
const SHOPPER_VUS = VUS - FLASH_VUS;
// a new flash sale starts every few seconds with its own product, created in setup()
const MAX_SALES = 100;
const SALE_SECONDS = Math.max(3, Math.ceil(DURATION_SECONDS / MAX_SALES));
const SALES = Math.ceil(DURATION_SECONDS / SALE_SECONDS) + 1;
const SALE_STOCK = Math.max(1, Math.floor(FLASH_VUS / 3));

const ordersPlaced = new Counter('orders_placed');
const ordersRejected = new Counter('orders_rejected');

// 409 (not enough stock) and 422 (empty cart) are normal answers of a shop under load; 5xx still counts as a failure
http.setResponseCallback(http.expectedStatuses(200, 201, 409, 422));

export const options = {
    scenarios: {
        shoppers: {
            executor: 'ramping-vus',
            exec: 'shopper',
            startVUs: 1,
            stages: [
                { duration: `${Math.ceil(DURATION_SECONDS * 0.2)}s`, target: SHOPPER_VUS },
                { duration: `${Math.ceil(DURATION_SECONDS * 0.6)}s`, target: SHOPPER_VUS },
                { duration: `${Math.ceil(DURATION_SECONDS * 0.2)}s`, target: 0 },
            ],
        },
        flash_sale: {
            executor: 'constant-vus',
            exec: 'flashSale',
            vus: FLASH_VUS,
            duration: DURATION,
        },
    },
    thresholds: {
        http_req_failed: ['rate<0.01'],
        http_req_duration: ['p(95)<1500'],
        checks: ['rate>0.99'],
        orders_placed: ['count>0'],
        orders_rejected: ['count>0'],
    },
};

export function setup() {
    const runId = Date.now();
    // names must be unique, a product or category name is at most 25 symbols
    const brandId = create('/brands', { brandName: `k6 Brand ${runId}` });
    const categoryId = create('/categories', { name: `k6 Cat ${runId}`, description: 'Created by the k6 load test' });
    const product = (name, quantity) => create('/products', {
        name, quantity, price: 100, description: 'Created by the k6 load test', brandId, categoryId,
    });

    const regular = [];
    for (let i = 0; i < 5; i++) {
        regular.push(product(`k6 P${i} ${runId}`, 10000));
    }
    const sales = [];
    for (let i = 0; i < SALES; i++) {
        sales.push(product(`k6 Sale${i} ${runId}`, SALE_STOCK));
    }
    return { firstCustomerId: runId * 1000, regular, sales, startedAt: Date.now() };
}

export function shopper(data) {
    const customerId = data.firstCustomerId + exec.vu.idInTest;

    if (Math.random() < 0.1) {
        check(order(customerId), { 'empty cart is rejected (422)': (r) => r.status === 422 });
    } else {
        const productId = data.regular[Math.floor(Math.random() * data.regular.length)];
        const quantity = 1 + Math.floor(Math.random() * 3);
        check(http.get(`${API}/products/${productId}`, { tags: { name: 'GET /products/{id}' } }),
            { 'product is read (200)': (r) => r.status === 200 });
        check(addToCart(customerId, productId, quantity), { 'added to the cart (200)': (r) => r.status === 200 });
        check(order(customerId), { 'order is created (200)': (r) => r.status === 200 });
    }
    sleep(0.3 + Math.random() * 0.7);
}

export function flashSale(data) {
    const customerId = data.firstCustomerId + exec.vu.idInTest;
    const elapsedSeconds = (Date.now() - data.startedAt) / 1000;
    const sale = Math.floor(elapsedSeconds / SALE_SECONDS);
    const productId = data.sales[sale % data.sales.length];

    const added = addToCart(customerId, productId, 1);
    // 409: this user came too late, the product is already sold out
    check(added, { 'flash sale: added or sold out (200, 409)': (r) => r.status === 200 || r.status === 409 });

    if (added.status === 200) {
        // everybody presses "Order" at the same moment, in the middle of the sale
        sleepUntil(data.startedAt + (sale + 0.5) * SALE_SECONDS * 1000);
        const placed = order(customerId);
        check(placed, { 'flash sale: ordered or sold out (200, 409)': (r) => r.status === 200 || r.status === 409 });
        if (placed.status !== 200) {
            // a rejected order keeps the cart: empty it before the next sale
            http.del(`${API}/carts/${customerId}`, null, { tags: { name: 'DELETE /carts/{id}' } });
        }
    }
    sleepUntil(data.startedAt + (sale + 1) * SALE_SECONDS * 1000);
}

function create(path, body) {
    const response = post(path, body);
    if (response.status !== 201) {
        fail(`setup: POST ${path} answered ${response.status}: ${response.body}`);
    }
    return response.json('id');
}

function addToCart(cartId, productId, quantity) {
    return post('/carts/update', { cartId, productId, quantity });
}

function order(customerId) {
    const response = post('/orders', { customerId });
    if (response.status === 200) {
        ordersPlaced.add(1);
    } else {
        ordersRejected.add(1, { status: String(response.status) });
    }
    return response;
}

function post(path, body) {
    return http.post(`${API}${path}`, JSON.stringify(body), {
        headers: { 'Content-Type': 'application/json' },
        tags: { name: `POST ${path}` },
    });
}

function sleepUntil(timestamp) {
    const seconds = (timestamp - Date.now()) / 1000;
    if (seconds > 0) {
        sleep(seconds);
    }
}

/** "90s", "1m30s", "1h" -> seconds */
function toSeconds(duration) {
    const units = { h: 3600, m: 60, s: 1 };
    if (!/^(\d+[hms])+$/.test(duration)) {
        throw new Error(`DURATION must look like 45s or 1m30s, got "${duration}"`);
    }
    return duration.match(/\d+[hms]/g)
        .reduce((total, part) => total + parseInt(part, 10) * units[part.slice(-1)], 0);
}
