#!/usr/bin/env bash
# Smoke test of a running shop through the gateway: product -> image -> cart -> order.
# Needs only bash and curl. Start the shop first: docker compose up --build -d --wait
#   ./scripts/e2e.sh                         # against http://localhost:8072
#   BASE_URL=http://host:8072 ./scripts/e2e.sh
#   GRAFANA_URL=http://localhost:3000 ./scripts/e2e.sh   # also check the order's trace and logs (profile observability)
set -euo pipefail

BASE_URL="${BASE_URL:-http://localhost:8072}"
GRAFANA_URL="${GRAFANA_URL:-}"
API="$BASE_URL/api/v1"
RUN_ID="$(date +%s)"          # unique names: brands and products must be unique, the script can run many times
CUSTOMER_ID="$RUN_ID"         # the cart id is the customer id

STATUS=""
BODY=""

fail() {
    echo "FAIL: $*" >&2
    [ -n "$BODY" ] && echo "  last response ($STATUS): $BODY" >&2
    exit 1
}

# request METHOD PATH [curl args...]: sets STATUS and BODY
request() {
    local method="$1" path="$2"
    shift 2
    local response
    response="$(curl -sS -X "$method" -w $'\n%{http_code}' "$@" "$API$path")" || fail "$method $path: no connection"
    STATUS="${response##*$'\n'}"
    BODY="${response%$'\n'*}"
}

post_json() {
    request POST "$1" -H 'Content-Type: application/json' -d "$2"
}

expect_status() {
    [ "$STATUS" = "$1" ] || fail "$2: expected HTTP $1, got $STATUS"
    echo "ok   $2"
}

# the first "key":value of the JSON body (no jq needed for these flat checks)
json_value() {
    grep -o "\"$1\":\"\{0,1\}[^,\"}]*" <<<"$BODY" | head -n 1 | sed 's/^[^:]*:"\{0,1\}//'
}

echo "Waiting for the gateway routes at $BASE_URL ..."
for _ in $(seq 1 40); do
    STATUS="$(curl -s -o /dev/null -w '%{http_code}' "$API/brands" || true)"
    [ "$STATUS" = 200 ] && break
    sleep 3
done
[ "$STATUS" = 200 ] || fail "the gateway does not route /api/v1/brands (HTTP $STATUS)"

# A freshly started service may not see its neighbours in Eureka yet and answers 503. Probes without side effects:
# a cart item with an unknown product (cart -> product answers 404), an order from an empty cart (order -> cart, 422).
wait_for() {
    local expected="$1" description="$2"
    shift 2
    for _ in $(seq 1 40); do
        post_json "$@"
        [ "$STATUS" = "$expected" ] && return 0
        sleep 3
    done
    fail "$description"
}
echo "Waiting for the services to discover each other ..."
wait_for 404 "cart-service does not reach product-service" /carts/update "{\"cartId\":$CUSTOMER_ID,\"productId\":0,\"quantity\":1}"
wait_for 422 "order-service does not reach cart-service" /orders "{\"customerId\":$CUSTOMER_ID}"

# --- catalogue
post_json /brands "{\"brandName\":\"E2E Brand $RUN_ID\"}"
expect_status 201 "create brand"
BRAND_ID="$(json_value id)"

post_json /categories "{\"name\":\"E2E Category $RUN_ID\",\"description\":\"Created by the e2e script\"}"
expect_status 201 "create category"
CATEGORY_ID="$(json_value id)"

post_json /products "{\"name\":\"E2E Phone $RUN_ID\",\"description\":\"Created by the e2e script\",\"price\":100,\"quantity\":5,\"brandId\":$BRAND_ID,\"categoryId\":$CATEGORY_ID}"
expect_status 201 "create product (5 in stock, price 100)"
PRODUCT_ID="$(json_value id)"

# the file content comes from stdin (@-): no temp file, works the same in Linux, macOS and Git Bash
request POST "/products/$PRODUCT_ID" -F "file=@-;filename=e2e.png;type=image/png" <<<"not a real png"
expect_status 200 "upload product image to MinIO"
grep -q 'product-images/.*e2e\.png' <<<"$BODY" || fail "the product has no image link"

# --- cart
post_json /carts/update "{\"cartId\":$CUSTOMER_ID,\"productId\":$PRODUCT_ID,\"quantity\":2}"
expect_status 200 "add 2 items to the cart"

post_json /carts/update "{\"cartId\":$CUSTOMER_ID,\"productId\":$PRODUCT_ID,\"quantity\":10}"
expect_status 409 "adding more than in stock is rejected"

# --- order
# The order request starts the trace itself (W3C traceparent, sampled): its id is known without reading it from
# the response, and the gateway continues it like a trace coming from a browser or another service.
TRACE_ID="$(od -An -N16 -tx1 /dev/urandom | tr -d ' 
')"
SPAN_ID="$(od -An -N8 -tx1 /dev/urandom | tr -d ' 
')"
request POST /orders -H 'Content-Type: application/json' -H "traceparent: 00-$TRACE_ID-$SPAN_ID-01"     -d "{\"customerId\":$CUSTOMER_ID}"
expect_status 200 "place the order"
[ "$(json_value status)" = CREATED ] || fail "order status is not CREATED"
[ "$(json_value total)" = 200.00 ] || fail "order total is not 200.00"
ORDER_ID="$(json_value id)"

request GET "/products/$PRODUCT_ID"
expect_status 200 "read the product"
[ "$(json_value quantity)" = 3 ] || fail "stock is not 3 after the order"
echo "ok   stock decreased from 5 to 3"

request GET "/carts/$CUSTOMER_ID"
grep -q '"items":{}' <<<"$BODY" || fail "the cart was not cleared"
echo "ok   cart cleared"

post_json /orders "{\"customerId\":$CUSTOMER_ID}"
expect_status 422 "an order from an empty cart is rejected"

request GET "/orders/$ORDER_ID"
expect_status 200 "read the order"

# --- observability: the order is one trace across the services, and its logs are found by the trace id
# Grafana proxies the queries to its datasources (Tempo, Loki); export is batched, so wait a few seconds.
if [ -n "$GRAFANA_URL" ]; then
    # grafana_until DESCRIPTION PATTERN PATH [curl args...]: waits until the response contains PATTERN
    grafana_until() {
        local description="$1" pattern="$2" path="$3"
        shift 3
        for _ in $(seq 1 20); do
            BODY="$(curl -sS -G "$@" "$GRAFANA_URL/api/datasources/proxy/uid/$path" || true)"
            grep -q "$pattern" <<<"$BODY" && { echo "ok   $description"; return 0; }
            sleep 2
        done
        STATUS="Grafana"
        fail "$description"
    }
    for service in gateway-server order-service cart-service product-service; do
        grafana_until "trace $TRACE_ID has spans of $service" "\"stringValue\":\"$service\""             "tempo/api/v2/traces/$TRACE_ID"
    done
    grafana_until "logs of the order are found in Loki by the trace id" "Order $ORDER_ID created"         "loki/loki/api/v1/query_range" --data-urlencode "query={service_name=\"order-service\"} | trace_id=\"$TRACE_ID\""         --data-urlencode "since=15m"
fi

echo "PASSED: order $ORDER_ID"
