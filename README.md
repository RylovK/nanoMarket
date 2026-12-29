# nanoMarket

[![CI](https://github.com/RylovK/nanoMarket/actions/workflows/ci.yml/badge.svg)](https://github.com/RylovK/nanoMarket/actions/workflows/ci.yml)

A learning project: an online shop built as Spring Cloud microservices. Every technology here solves a real
task of the shop, and the project grows stage by stage towards Kafka, observability, search, analytics and Kubernetes
(see [Roadmap](#roadmap)).

**Stack:** Java 25, Spring Boot 4.2, Spring Cloud 2026.0 (Config Server, Eureka, Gateway, LoadBalancer,
HTTP Service Clients), Apache Kafka (KRaft), Redpanda Console, Resilience4j, Spring Data JPA, Liquibase, MapStruct, PostgreSQL, Redis, MinIO,
OpenTelemetry, Grafana LGTM (Tempo, Prometheus, Loki), k6, Docker Compose, Testcontainers, WireMock, JaCoCo,
GitHub Actions.

## Architecture

```mermaid
flowchart TB
    client([Client]) -->|"/api/v1/**"| gateway[Gateway Server]
    config[Config Server] -.->|configuration| apps
    eureka[Eureka Server] -.->|discovery| apps

    subgraph apps[Spring services]
        gateway --> product[Product Service]
        gateway --> cart[Cart Service]
        gateway --> order[Order Service]
        order -->|cart| cart
        cart -->|stock| product
        order -->|stock| product
    end

    order <-->|"saga: commands, events"| kafka{{Kafka}}
    kafka <-->|reservation| product
    kafka -->|order confirmed| cart

    product --> productdb[(Postgres<br/>product_db)]
    product --> minio[(MinIO<br/>images)]
    cart --> redis[(Redis<br/>carts)]
    order --> orderdb[(Postgres<br/>order_db)]
```

| Service | Port | Responsibility |
|---|---|---|
| Gateway Server | 8072 | Single entry point, routes `/api/v1/**` to the services |
| Product Service | 8081 | Catalogue (products, brands, categories), images, stock and its reservation |
| Cart Service | 8082 | Shopping carts in Redis, checks stock when an item is added, clears the cart of a confirmed order |
| Order Service | 8083 | Checkout: builds the order from the cart and runs the saga that reserves or releases the stock over Kafka |
| Config Server | 8071 | Configuration of all services (`ConfigServer/src/main/resources/config`) |
| Eureka Server | 8070 | Service registry |

Every service sends traces, metrics and logs over OTLP to Grafana LGTM (`otel-lgtm`, Grafana on port 3000).

More: [architecture, observability and the checkout flow](docs/architecture.md),
[architecture decisions (ADR)](docs/adr/README.md).

## Getting started

You need **Docker** with Compose v2. The jars are built inside Docker, so no local JDK is required
(Java 25 is needed only to run the tests or the services from the IDE).

```bash
git clone https://github.com/RylovK/nanoMarket.git
cd nanoMarket
cp .env.example .env              # local secrets, git-ignored: set your values
docker compose up --build -d --wait
./scripts/e2e.sh                  # smoke test: product -> cart -> order
GRAFANA_URL=http://localhost:3000 ./scripts/e2e.sh   # plus: traces, logs, metrics, dashboard, alerts
docker compose run --rm k6        # load test: checkouts and flash sales, watch them in Grafana
```

- API through the gateway: `http://localhost:8072/api/v1/{products,brands,categories,carts,orders}`.
- OpenAPI of a service: `http://localhost:8072/v3/api-docs/<service-id>`, e.g. `product-service`.
- Grafana: `http://localhost:3000` (no login). Dashboards → nanoMarket → `nanoMarket Overview & Checkout`: a diamond on
  a latency graph (an exemplar) opens its trace. Explore: Tempo for traces, Loki for logs
  (`{service_name="order-service"}`), Prometheus for metrics; a trace links to its logs and back.
- Load test: 20 virtual users for 45 seconds by default, e.g. `docker compose run --rm -e VUS=50 -e DURATION=2m k6`
  for more. The flash sales make users race for the last items, so the alert about failed stock reservations fires.
- Placing an order answers `202` with a `PENDING` order; poll `GET /api/v1/orders/{id}` until it is `CONFIRMED` or `CANCELLED`.
- Redpanda Console: `http://localhost:8085` (Kafka topics, messages with headers, consumer groups).
- Eureka dashboard: `http://localhost:8070`, MinIO console: `http://localhost:9001`.
- Compose profiles (`COMPOSE_PROFILES` in `.env`): `infra` (Postgres, Redis, MinIO, Kafka, Redpanda Console), `apps` (the Spring services),
  `observability` (Grafana LGTM); `loadtest` (k6) is only run by hand. Infrastructure only, to run the services from the IDE:
  `docker compose --profile infra up -d` (Kafka is then at `localhost:9094`: `KAFKA_BOOTSTRAP_SERVERS=localhost:9094`; add `--profile observability` and
  `OTEL_HOST=localhost` for telemetry).
- The databases start empty; after a Postgres major upgrade recreate them with `docker compose down -v`.

Tests (Docker must be running):

```bash
./mvnw verify
```

Unit tests and integration tests on Testcontainers (Postgres, Redis, MinIO, Kafka; the images are taken from
`docker-compose.yml`) with WireMock in place of the neighbouring services. Coverage report:
`<module>/target/site/jacoco/index.html`.

## What is done

Stage 0: modernization of the original Java 17 / Spring Boot 3.4 project.

- Java 25 with virtual threads, Spring Boot 4, Spring Cloud 2026;
- reliable checkout: consistent stock reservation, careful retries and circuit breakers, standard error responses;
- a database per service, configuration in the repository, secrets out of git;
- containers built from one Dockerfile, the whole shop starts with one command;
- integration tests on real infrastructure (Testcontainers), an end-to-end test of the running shop, CI with image
  publishing, automatic dependency updates;
- documentation: architecture diagrams and decision records.

Stage 1: observability.

- one trace per request across the gateway, the services, SQL and Redis, with the logs of that request next to it
  (OpenTelemetry, Grafana LGTM); JSON logs;
- business metrics of the checkout and latency histograms with exemplars that lead from a graph to the trace;
- a Grafana dashboard and alert rules provisioned from git, a k6 load test with flash sales;
- all of it except the load test is checked by the end-to-end test in CI.

Stage 2: Kafka, in progress. Step 2.1 is done:

- the checkout is a saga: the order is accepted as `PENDING` and confirmed once the stock is reserved over Kafka;
  cancelling it or a timeout returns the stock;
- the cart is cleared by the `OrderConfirmedEvent`, the Order Service does not call it for that;
- idempotent consumers, retries and dead-letter topics; a trace continues through Kafka.

Next, step 2.2: e-mail notifications, catalogue events, Kafka panels in Grafana.

## Roadmap

The detailed plan (in Russian) is in [plan/ROADMAP.md](plan/ROADMAP.md).

1. **Observability:** OpenTelemetry, Grafana LGTM (Tempo, Prometheus, Loki), structured logs.
2. **Kafka:** event-driven checkout as a saga, notifications of order status changes.
3. **Reliable events:** transactional outbox with Debezium, Avro and Schema Registry.
4. **Search:** Elasticsearch instead of `LIKE` queries.
5. **Analytics and activity:** ClickHouse for reports, Cassandra/ScyllaDB for recently viewed products.
6. **Security:** Keycloak, OAuth2 at the gateway, the customer taken from the JWT.
7. **Spring AI:** hybrid search and a shop assistant with tools and RAG.
8. **Kubernetes:** k3d, Helm charts, the platform instead of Eureka and Config Server.
