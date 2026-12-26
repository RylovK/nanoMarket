# 0008. OpenTelemetry over OTLP into Grafana LGTM

- **Status:** Accepted
- **Date:** 2026-12-07

## Context

A checkout goes through the gateway, the order, cart and product services, Postgres and Redis. When it fails or is
slow, the logs of five containers have to be read side by side and matched by time. The next stages make it harder:
Kafka turns the checkout into an asynchronous saga. We need one place where a request is seen as a whole: its trace,
the logs of every service it touched and the metrics of the services.

## Decision

- **Instrumentation:** Spring Boot's own: Micrometer Observation with the OpenTelemetry bridge
  (`spring-boot-starter-opentelemetry`). The HTTP server and client, Spring Cloud Gateway, Redis (Lettuce) and,
  with `datasource-micrometer`, JDBC are observed without code. No Java agent.
- **One protocol, one endpoint:** traces, metrics (Micrometer OTLP registry) and logs are pushed over OTLP/HTTP to
  `management.opentelemetry.otlp.endpoint`, set once in the Config Server configuration. The OTLP sender is the
  JDK HttpClient: the default OkHttp 5 sender clashes with the OkHttp 4 of the MinIO client.
- **Backend:** `grafana/otel-lgtm` in the compose profile `observability`: an OpenTelemetry Collector in front of
  Tempo (traces), Prometheus (metrics) and Loki (logs), and Grafana with the datasources linked to each other
  (trace -> logs, log -> trace, metric exemplar -> trace).
- **Logs:** Spring Boot exports OTLP logs but does not bridge Logback to OpenTelemetry. The shared module
  `observability` attaches the OpenTelemetry Logback appender to the root logger in code, so Spring Boot keeps
  control of the console. In Compose the console is JSON (ECS) with the trace and span ids.
- **What is traced:** every request (sampling probability 1.0, a learning stand). A trace starts only with an
  incoming request or message: background work (Eureka registry fetches and heartbeats, connection pool and Redis
  calls outside a request) produces no traces. Infrastructure requests (`/actuator/**`, `/eureka/**`) are not
  observed at all.
- **Histograms and exemplars:** the timers of HTTP requests, the checkout and SQL queries export histogram buckets
  (`percentiles-histogram`), so Prometheus computes p50/p95/p99 across instances. The buckets carry OTLP exemplars:
  a `trace_id` that leads from a point on a latency graph to the trace in Tempo.
- **Business metrics** are recorded by the service that owns the fact: `orders_created_total` and
  `order_checkout_duration_seconds` (by `outcome`) in the order service, `stock_reservation_failed_total` (by
  `reason`) in the product service. They are registered at startup, so 0 is exported before the first event and
  `increase()` does not miss it.
- **Dashboard and alerts from git:** `docker/grafana/` holds the dashboard `nanoMarket Overview & Checkout` and four
  Grafana Unified Alerting rules (5xx ratio, checkout p95, open circuit breaker, spike of failed reservations),
  mounted read-only next to the dashboards built into the image.
- **Load:** `scripts/k6-checkout.js` (compose profile `loadtest`) buys through the gateway and runs flash sales, where
  users race for the last items, so that the graphs and alerts can be seen at work.
- **Check:** `scripts/e2e.sh` with `GRAFANA_URL` starts the order's trace itself (`traceparent` header) and checks
  that Tempo has its spans from the gateway, order, cart and product services, that Loki has the order's log line
  and Prometheus an exemplar with that trace id, and that the business metrics, the dashboard and the alert rules are
  in place. CI runs it on every pull request.

## Alternatives

- **OpenTelemetry Java agent:** wider automatic instrumentation, but a second instrumentation layer next to
  Micrometer, which Spring Boot, Spring Cloud and Resilience4j already use; Spring Boot 4 made the
  Micrometer + OpenTelemetry SDK path first class.
- **OTLP straight into Tempo, Loki and Prometheus (no collector):** all three accept OTLP today. The collector costs
  nothing here (it is inside the LGTM image) and keeps the services unaware of the backends; it is also where
  batching, retries, filtering and tail sampling live. Revisited in Stage 8, when the components are deployed
  separately in Kubernetes.
- **Prometheus scraping `/actuator/prometheus`:** the classic pull model; push over OTLP keeps all three signals on
  one path and needs no scrape configuration per service.
- **Logs collected from the container output (Promtail/Alloy):** no code in the services, but the trace context
  would have to be parsed back out of the text; the appender sends it as structured fields.
- **A `logback-spring.xml` in the shared module:** Spring Boot's console setup, including the structured format
  chosen by a property, would be replaced by the file.

## Consequences

- One `POST /orders` is one trace across the gateway, the three services, Postgres and Redis; its logs are found by
  the trace id, and metrics of all services are in one Prometheus.
- Every service depends on the `observability` module; a new service gets the same setup by adding the dependency.
- A service run without the collector (from the IDE, or Compose without the profile) works as usual and only logs
  export warnings. Tests do not export anything.
- Log lines written before the application context starts (banner, Config Server import) reach the console only.
- Histogram buckets multiply the number of time series: they are enabled per metric, not for every timer.
- The dashboard and the alert rules change through git. Edits of the dashboard in the UI are for experiments and have
  to be exported to the JSON file. The alerts have no contact point: they are visible in Grafana only.
- The outcome `upstream_error` of the checkout is any technical failure, the order database included.
- `hibernate.show_sql` is gone: it printed past the logger and broke the JSON logs; the SQL is in the trace.
