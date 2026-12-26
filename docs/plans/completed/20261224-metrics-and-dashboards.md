# Stage 1.2: Business Metrics, Exemplars, Grafana Dashboards & Alerts, and k6 Load Test

## Overview

Complete **Stage 1 (Observability)** of `plan/ROADMAP.md` by finishing step **1.2 Metrics and Dashboards**:
1. Enable histogram buckets on HTTP and checkout timers so Prometheus/Grafana compute true percentiles (`p50`/`p95`/`p99`) and render clickable **exemplars** (`trace_id` → Tempo trace) directly on latency panels.
2. Instrument domain business metrics owned by their respective services:
   - `ProductService`: `stock_reservation_failed_total` (`reason = out_of_stock | not_found`) — stays intact when Stage 2 moves reservation into a Kafka saga.
   - `OrderService`: `orders_created_total` and `order_checkout_duration_seconds` (`outcome = success | empty_cart | insufficient_stock | upstream_error`) wrapping the full checkout flow outside the DB transaction.
3. Provision a Git-managed Grafana dashboard (`nanoMarket Overview & Checkout`) and Grafana Unified Alerting rules into `otel-lgtm` without overwriting the built-in LGTM dashboards (`RED Metrics`, `JVM Metrics`).
4. Add a `k6` load-test script (`scripts/k6-checkout.js`) wired into `docker-compose.yml` under profile `loadtest` (`grafana/k6`), and extend `scripts/e2e.sh` so CI automatically verifies business metrics, histogram buckets, exemplars, and Grafana provisioning.

## Context (from discovery)

- **Existing observability stack (`Observability` + `ConfigServer` + `docker-compose.yml`):**
  - `spring-boot-starter-opentelemetry` (Spring Boot `4.2.0`) + `micrometer-registry-otlp:1.18.0` push OTLP metrics every `15s` (`base-time-unit: seconds`) to `otel-lgtm:4318`.
  - Live verification confirmed `OtlpMeterRegistry` already attaches OTLP exemplars (`trace_id`, `span_id`), Prometheus runs with `--enable-feature=exemplar-storage`, and Grafana `prometheus` datasource already links `trace_id` exemplars to `tempo`.
  - **Gap found:** percentile histograms are currently off, so `http_server_requests_seconds_bucket` only exports `le="+Inf"`, preventing `histogram_quantile(...)` and bucket-level exemplars on latency graphs.
- **Files & components involved:**
  - `ConfigServer/src/main/resources/config/application.yml`
  - `Observability/src/test/java/my/project/observability/ObservabilityAutoConfigurationTest.java`
  - `ProductService/src/main/java/my/project/productservice/service/impl/ProductServiceImpl.java` (+ unit & IT tests)
  - `OrderService/src/main/java/my/project/orderservice/controller/OrderController.java`, `service/CheckoutService.java` (new facade), `service/impl/CheckoutServiceImpl.java` (+ unit & IT tests)
  - `docker/grafana/provisioning/dashboards/nanomarket.yaml`, `docker/grafana/dashboards/nanomarket-overview.json`, `docker/grafana/provisioning/alerting/nanomarket-alerts.yaml`
  - `docker-compose.yml`, `scripts/k6-checkout.js`, `scripts/e2e.sh`
  - `README.md`, `docs/architecture.md`, `docs/adr/0008-opentelemetry-and-grafana-lgtm.md`, `plan/ROADMAP.md`
- **Test note for Spring Boot 4.2:** `@SpringBootTest` disables metric recording unless annotated with `@AutoConfigureMetrics(export = false)` (`org.springframework.boot.micrometer.metrics.test.autoconfigure.AutoConfigureMetrics`), which registers an in-memory `MeterRegistry` without exporting to OTLP.

## Development Approach

- **Testing approach:** Regular (implement focused change, then add/update unit & integration tests in the same task).
- **Multi-agent workflow:** Antigravity orchestrates and reviews; Claude Code executes tasks sequentially in `D:\Projects\nanoMarket` with `no_commits: true`.
- **CRITICAL: Never create git commits.** Leave all changes uncommitted in the working tree for user review.
- Complete each task fully and ensure all relevant tests pass (`./mvnw test` / `./mvnw verify`) before moving to the next task.
- Keep `OrderServiceImpl.createOrder` `@Transactional` boundary narrow (around DB persistence only); do **not** wrap remote HTTP calls to `CartService` / `ProductService` in a DB transaction when timing checkout.

## Testing Strategy

- **Unit tests (`*Test`, Surefire):**
  - Verify `SimpleMeterRegistry` counters and timers across all success and failure outcomes (`ProductServiceImplTest`, `CheckoutServiceImplTest`, `ObservabilityAutoConfigurationTest`).
- **Integration tests (`*IT`, Failsafe + Testcontainers + WireMock):**
  - `StockReservationIT`: assert `stock.reservation.failed` increments for rejected concurrent buyers (`@AutoConfigureMetrics(export = false)`).
  - `CheckoutIT`: assert `orders.created` and `order.checkout.duration` tags (`success`, `empty_cart`, `insufficient_stock`, `upstream_error`).
- **End-to-end & CI (`scripts/e2e.sh`):**
  - When `GRAFANA_URL` is set (as in GitHub Actions `e2e` job), verify provisioned dashboard UID, alert rules, business metrics in Prometheus, non-trivial histogram buckets, and exemplar `trace_id`.
- **Load test (`k6`):**
  - Run `docker compose run --rm k6` against the live Docker Compose stack to populate Grafana panels with realistic traffic and contention.

## Progress Tracking

- Mark completed items with `[x]` immediately when done.
- Add newly discovered tasks with `[+]` prefix and blockers with `[!]` prefix.

## Solution Overview & Technical Details

### 1. Metric Names & Tags (Micrometer → OTLP → Prometheus)

| Micrometer Name | Type | Service | Prometheus Name | Tags | Notes |
|---|---|---|---|---|---|
| `orders.created` | `Counter` | `order-service` | `orders_created_total` | *(standard resource labels)* | Incremented once per persisted order |
| `order.checkout.duration` | `Timer` (histogram) | `order-service` | `order_checkout_duration_seconds_{bucket,count,sum}` | `outcome`: `success`, `empty_cart`, `insufficient_stock`, `upstream_error` | Times full `CheckoutService.placeOrder` flow; precedes Stage 2 `order.saga.duration` |
| `stock.reservation.failed` | `Counter` | `product-service` | `stock_reservation_failed_total` | `reason`: `out_of_stock`, `not_found` | Recorded in `ProductServiceImpl.reserveProducts` before throwing |

### 2. Histogram & Exemplar Configuration

In `ConfigServer/src/main/resources/config/application.yml`:
```yaml
management:
  metrics:
    distribution:
      percentiles-histogram:
        http.server.requests: true
        http.client.requests: true
        order.checkout.duration: true
        jdbc.query: true
```
With `percentiles-histogram: true`, `OtlpMeterRegistry` emits explicit histogram buckets and samples exemplars (`trace_id`, `span_id`) per bucket, unlocking `histogram_quantile(0.95, ...)` + exemplar markers in Grafana.

### 3. Grafana Provisioning Layout (`grafana/otel-lgtm:0.42.0`, Grafana `13.3.2`)

Mount read-only into `otel-lgtm` without shadowing `/otel-lgtm/grafana/conf/provisioning/dashboards/grafana-dashboards.yaml`:
- `./docker/grafana/provisioning/dashboards/nanomarket.yaml:/otel-lgtm/grafana/conf/provisioning/dashboards/nanomarket.yaml:ro`
- `./docker/grafana/dashboards:/otel-lgtm/nanomarket-dashboards:ro`
- `./docker/grafana/provisioning/alerting/nanomarket-alerts.yaml:/otel-lgtm/grafana/conf/provisioning/alerting/nanomarket-alerts.yaml:ro`

Dashboard **`nanoMarket Overview & Checkout`** (`uid: nanomarket-overview`, folder `nanoMarket`):
- **Row 1 — Business & Checkout:** Orders Created (stat + rate with exemplars), Checkout Latency p50/p95/p99 (time series with `exemplar: true`), Checkout Outcomes by `outcome`, Stock Reservation Failures by `reason`.
- **Row 2 — Service RED Metrics:** Request Rate (RPS) by `service_name`, HTTP 5xx Error Ratio by `service_name`, HTTP Server p95 Latency by `service_name` (`exemplar: true`).
- **Row 3 — Resilience & Database:** Resilience4j Circuit Breaker Open State (`resilience4j_circuitbreaker_state{state="open"}`), Resilience4j Retry Calls (`resilience4j_retry_calls_total`), HikariCP Active & Pending Connections, JDBC Query p95 Latency (`jdbc_query_seconds_bucket`).

Alert rules (`folder: nanoMarket`, `datasourceUid: prometheus`, `noDataState: OK`):
1. `nanomarket-high-5xx-rate`: 5xx ratio > `0.05` over `2m` (`for: 1m`)
2. `nanomarket-high-checkout-p95`: checkout p95 > `1.0s` over `2m` (`for: 1m`)
3. `nanomarket-cb-open`: `max(resilience4j_circuitbreaker_state{state="open"}) > 0` (`for: 30s`)
4. `nanomarket-stock-fail-spike`: `sum(increase(stock_reservation_failed_total[2m])) > 10` (`for: 0s`)

---

## Implementation Steps

### Task 1: Enable histogram buckets & verify OTLP exemplars

**Files:**
- Modify: `ConfigServer/src/main/resources/config/application.yml`
- Modify: `Observability/src/test/java/my/project/observability/ObservabilityAutoConfigurationTest.java`

- [x] Enable `management.metrics.distribution.percentiles-histogram` for `http.server.requests`, `http.client.requests`, and `order.checkout.duration` in `ConfigServer/src/main/resources/config/application.yml`
- [x] Add unit/context test in `ObservabilityAutoConfigurationTest` verifying `OtlpMeterRegistry` is wired with an `ExemplarContextProvider` when tracing and OTLP metrics export are active
- [x] Run `./mvnw -pl Observability,ConfigServer test` — must pass before Task 2

### Task 2: Add `stock.reservation.failed` metric in ProductService

**Files:**
- Modify: `ProductService/src/main/java/my/project/productservice/service/impl/ProductServiceImpl.java`
- Modify: `ProductService/src/test/java/my/project/productservice/service/impl/ProductServiceImplTest.java`
- Modify: `ProductService/src/test/java/my/project/productservice/StockReservationIT.java`

- [x] Inject `MeterRegistry` into `ProductServiceImpl` and increment counter `stock.reservation.failed` with tag `reason="not_found"` when product does not exist and `reason="out_of_stock"` when `decreaseStock` returns `0` for an existing product
- [x] Update `ProductServiceImplTest` using `SimpleMeterRegistry` to assert zero failures on successful reservation, `reason="out_of_stock"` on insufficient stock, and `reason="not_found"` on missing product
- [x] Annotate `StockReservationIT` with `@AutoConfigureMetrics(export = false)` and assert `stock.reservation.failed` (`reason="out_of_stock"`) increments as expected during concurrent contention
- [x] Run `./mvnw -pl ProductService verify` — must pass before Task 3

### Task 3: Add `CheckoutService` with `orders.created` and `order.checkout.duration` in OrderService

**Files:**
- Create: `OrderService/src/main/java/my/project/orderservice/service/CheckoutService.java`
- Create: `OrderService/src/main/java/my/project/orderservice/service/impl/CheckoutServiceImpl.java`
- Modify: `OrderService/src/main/java/my/project/orderservice/controller/OrderController.java`
- Create: `OrderService/src/test/java/my/project/orderservice/service/impl/CheckoutServiceImplTest.java`
- Modify: `OrderService/src/test/java/my/project/orderservice/CheckoutIT.java`

- [x] Create `CheckoutService` / `CheckoutServiceImpl` (no class-level `@Transactional`) orchestrating `productReservationService.checkStockAndReserveProducts(request)` + `orderService.createOrder(orderEntity)`
- [x] Record `orders.created` counter on success and `order.checkout.duration` timer in `finally` with low-cardinality tag `outcome` (`success`, `empty_cart`, `insufficient_stock`, `upstream_error`)
- [x] Update `OrderController.createOrder` to delegate to `checkoutService.placeOrder(orderRequest)`
- [x] Write `CheckoutServiceImplTest` with `SimpleMeterRegistry` covering `success`, `empty_cart` (`EmptyCartException`), `insufficient_stock` (`InsufficientStockException`), and `upstream_error` (`ServiceUnavailableException` / runtime failure)
- [x] Annotate `CheckoutIT` with `@AutoConfigureMetrics(export = false)` and assert `orders.created` and `order.checkout.duration` outcomes across happy-path and failure tests
- [x] Run `./mvnw -pl OrderService -am verify` — must pass before Task 4

### Task 4: Provision Grafana dashboard and alert rules from Git

**Files:**
- Create: `docker/grafana/provisioning/dashboards/nanomarket.yaml`
- Create: `docker/grafana/dashboards/nanomarket-overview.json`
- Create: `docker/grafana/provisioning/alerting/nanomarket-alerts.yaml`
- Modify: `docker-compose.yml`

- [x] Create `docker/grafana/provisioning/dashboards/nanomarket.yaml` pointing to `/otel-lgtm/nanomarket-dashboards` under folder `nanoMarket`
- [x] Create `docker/grafana/dashboards/nanomarket-overview.json` (`uid: nanomarket-overview`) with Business & Checkout, RED Metrics (with `exemplar: true`), and Resilience4j / HikariCP / JDBC panels against datasource `uid: prometheus`
- [x] Create `docker/grafana/provisioning/alerting/nanomarket-alerts.yaml` with the 4 Grafana Unified Alerting rules (`nanomarket-high-5xx-rate`, `nanomarket-high-checkout-p95`, `nanomarket-cb-open`, `nanomarket-stock-fail-spike`)
- [x] Mount the provisioning files and dashboard directory read-only into `otel-lgtm` in `docker-compose.yml`
- [x] Recreate `otel-lgtm` and verify via Grafana HTTP API (`/api/dashboards/uid/nanomarket-overview` and `/api/v1/provisioning/alert-rules`) that Grafana loads both dashboard and alert rules cleanly alongside built-in dashboards

### Task 5: Add k6 load test (`loadtest` profile) and extend `scripts/e2e.sh`

**Files:**
- Create: `scripts/k6-checkout.js`
- Modify: `docker-compose.yml`
- Modify: `scripts/e2e.sh`

- [x] Create `scripts/k6-checkout.js` with `setup()` seeding brand/category/products (including a low-stock product to trigger realistic `409` contention alongside `200` orders), ramped VU stages, checks, and thresholds
- [x] Add `k6` service (`grafana/k6:2.4.0`, `profiles: [ loadtest ]`, `networks: [ backend ]`, `./scripts:/scripts:ro`) to `docker-compose.yml`
- [x] Extend `scripts/e2e.sh` (`GRAFANA_URL` block) to trigger a stock-insufficient reservation attempt and verify:
  - provisioned dashboard `nanomarket-overview` and alert rules exist in Grafana;
  - `orders_created_total`, `stock_reservation_failed_total`, and multi-bucket `order_checkout_duration_seconds_bucket` are present in Prometheus;
  - `/api/v1/query_exemplars` returns exemplars with `trace_id`
- [x] Rebuild affected service images, run `GRAFANA_URL=http://localhost:3000 ./scripts/e2e.sh` and a short `docker compose run --rm k6` smoke load test — all checks must pass

### Task 6: Final verification & documentation updates

**Files:**
- Modify: `plan/ROADMAP.md`
- Modify: `docs/architecture.md`
- Modify: `docs/adr/0008-opentelemetry-and-grafana-lgtm.md`
- Modify: `README.md`

- [x] Update `plan/ROADMAP.md` (mark `1.2 Метрики и дашборды` ✅ and Stage 1 complete)
- [x] Document business metrics, histogram exemplars, provisioned Grafana dashboard/alerts, and `k6` load test in `docs/adr/0008-opentelemetry-and-grafana-lgtm.md`, `docs/architecture.md`, and `README.md`
- [x] Run full reactor test suite `./mvnw verify` and verify zero regressions and clean IDE diagnostics
- [x] Move completed plan to `docs/plans/completed/20261224-metrics-and-dashboards.md` (leave uncommitted per project git rules)

## Post-Completion

**Manual exploration in Grafana (`http://localhost:3000`):**
- Open **Dashboards → nanoMarket → nanoMarket Overview & Checkout** after running `docker compose run --rm k6`.
- Toggle/hover exemplar stars on **Checkout Latency** or **HTTP Server p95 Latency** panels and click **Query with Tempo** to jump straight from a latency spike into its distributed trace and correlated Loki logs.
- Check **Alerting → Alert rules → nanoMarket** to inspect the provisioned rules and states.
