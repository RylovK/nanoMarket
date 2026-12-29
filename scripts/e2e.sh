#!/usr/bin/env bash
# Smoke test of a running shop through the gateway: product -> image -> cart -> order (a saga over Kafka) -> cancellation.
# Needs only bash and curl. Start the shop first: docker compose up --build -d --wait
#   ./scripts/e2e.sh                         # against http://localhost:8072
#   BASE_URL=http://host:8072 ./scripts/e2e.sh
#   GRAFANA_URL=http://localhost:3000 ./scripts/e2e.sh   # also check traces, logs, metrics (profile observability)
set -euo pipefail

BASE_URL="${BASE_URL:-http://localhost:8072}"
GRAFANA_URL="${GRAFANA_URL:-}"
API="$BASE_URL/api/v1"
RUN_ID="$(date +%s)"          # unique names: brands and products must be unique, the script can run many times
CUSTOMER_ID="$RUN_ID"         # the cart id is the customer id
SECOND_CUSTOMER_ID=$((CUSTOMER_ID + 1))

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

# poll_until DESCRIPTION PATTERN PATH: repeats GET until the body contains PATTERN (the effect of a Kafka message)
poll_until() {
    for _ in $(seq 1 60); do
        request GET "$3"
        [ "$STATUS" = 200 ] && grep -q "$2" <<<"$BODY" && { echo "ok   $1"; return 0; }
        sleep 0.5
    done
    fail "$1: not reached within 30 s"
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

# a cart does not reserve anything: 4 items fit while 5 are in stock, but not after the first customer's order
post_json /carts/update "{\"cartId\":$SECOND_CUSTOMER_ID,\"productId\":$PRODUCT_ID,\"quantity\":4}"
expect_status 200 "add 4 items to the second customer's cart"

# --- order
# The order request starts the trace itself (W3C traceparent, sampled): its id is known without reading it from
# the response, and the gateway continues it like a trace coming from a browser or another service.
TRACE_ID="$(od -An -N16 -tx1 /dev/urandom | tr -d ' 
')"
SPAN_ID="$(od -An -N8 -tx1 /dev/urandom | tr -d ' 
')"
request POST /orders -H 'Content-Type: application/json' -H "traceparent: 00-$TRACE_ID-$SPAN_ID-01"     -d "{\"customerId\":$CUSTOMER_ID}"
expect_status 202 "the order is accepted"
[ "$(json_value status)" = PENDING ] || fail "order status is not PENDING"
[ "$(json_value total)" = 200.00 ] || fail "order total is not 200.00"
ORDER_ID="$(json_value id)"

# the stock is reserved asynchronously: order-service -> Kafka -> product-service -> Kafka -> order-service
ORDER_STATUS=PENDING
for _ in $(seq 1 60); do
    request GET "/orders/$ORDER_ID"
    [ "$STATUS" = 200 ] || fail "read the order: expected HTTP 200, got $STATUS"
    ORDER_STATUS="$(json_value status)"
    [ "$ORDER_STATUS" = PENDING ] || break
    sleep 0.5
done
case "$ORDER_STATUS" in
    CONFIRMED) echo "ok   the saga confirmed the order" ;;
    PENDING) fail "order $ORDER_ID is still PENDING after 30 s: is product-service consuming inventory.commands? (topics: http://localhost:8085)" ;;
    *) fail "order $ORDER_ID is $ORDER_STATUS instead of CONFIRMED, see failureReason" ;;
esac

request GET "/products/$PRODUCT_ID"
expect_status 200 "read the product"
[ "$(json_value quantity)" = 3 ] || fail "stock is not 3 after the order"
echo "ok   stock decreased from 5 to 3"

poll_until "cart cleared by OrderConfirmedEvent" '"items":{}' "/carts/$CUSTOMER_ID"

post_json /orders "{\"customerId\":$CUSTOMER_ID}"
expect_status 422 "an order from an empty cart is rejected"

post_json /orders "{\"customerId\":$SECOND_CUSTOMER_ID}"
expect_status 409 "the second customer's order is rejected: 4 items wanted, 3 left"

# --- cancellation: the saga compensates the reservation
request PUT "/orders/$ORDER_ID" -H 'Content-Type: application/json' -d '"CANCELLED"'
expect_status 200 "cancel the order"
[ "$(json_value status)" = CANCELLED ] || fail "order status is not CANCELLED"
poll_until "stock returned from 3 to 5 after the cancellation" '"quantity":5[,}]' "/products/$PRODUCT_ID"

# --- observability: the order is one trace across the services, and its logs are found by the trace id
# Its metrics are exported too, with exemplars that lead to the same trace.
# Grafana proxies the queries to its datasources (Tempo, Loki, Prometheus); export is batched (metrics: every 15 s),
# so wait a few seconds.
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
    # the messages of the saga belong to the same trace: its context travels in the Kafka record headers
    for topic in inventory.commands inventory.events order.events; do
        grafana_until "the trace continues through Kafka topic $topic" "\"name\":\"$topic process\"" \
            "tempo/api/v2/traces/$TRACE_ID"
    done
    grafana_until "logs of the order are found in Loki by the trace id" "Order $ORDER_ID created"         "loki/loki/api/v1/query_range" --data-urlencode "query={service_name=\"order-service\"} | trace_id=\"$TRACE_ID\""         --data-urlencode "since=15m"

    # metric_until DESCRIPTION PROMQL: waits until the query returns at least one series
    metric_until() {
        grafana_until "$1" '"value":\[' "prometheus/api/v1/query" --data-urlencode "query=$2"
    }
    metric_until "orders_created_total counts the order" 'orders_created_total > 0'
    for outcome in success empty_cart insufficient_stock; do
        metric_until "checkout duration is recorded with outcome $outcome" \
            "order_checkout_duration_seconds_count{outcome=\"$outcome\"} > 0"
    done
    metric_until "saga duration is recorded with outcome confirmed" \
        'order_saga_duration_seconds_count{outcome="confirmed"} > 0'
    # only a lost race for the stock increments it (see scripts/k6-checkout.js): here it is enough that it is exported
    metric_until "stock_reservation_failed_total is exported" \
        'stock_reservation_failed_total{reason="out_of_stock"} >= 0'
    metric_until "checkout duration has histogram buckets, not only +Inf" \
        'order_checkout_duration_seconds_bucket{le!="+Inf"}'
    grafana_until "exemplar of the checkout duration leads to trace $TRACE_ID" "\"trace_id\":\"$TRACE_ID\"" \
        "prometheus/api/v1/query_exemplars" --data-urlencode "query=order_checkout_duration_seconds_bucket" \
        --data-urlencode "start=$((RUN_ID - 60))" --data-urlencode "end=$((RUN_ID + 900))"

    # --- the dashboard and the alert rules provisioned from docker/grafana
    # grafana_has DESCRIPTION PATTERN PATH
    grafana_has() {
        BODY="$(curl -sS "$GRAFANA_URL/api/$3" || true)"
        STATUS="Grafana"
        grep -q "$2" <<<"$BODY" || fail "$1"
        echo "ok   $1"
    }
    grafana_has "the dashboard is provisioned" '"uid":"nanomarket-overview"' dashboards/uid/nanomarket-overview
    for rule in nanomarket-high-5xx-rate nanomarket-high-checkout-p95 nanomarket-cb-open nanomarket-stock-fail-spike; do
        grafana_has "alert rule $rule is provisioned" "\"uid\":\"$rule\"" v1/provisioning/alert-rules
    done
fi

echo "PASSED: order $ORDER_ID"
