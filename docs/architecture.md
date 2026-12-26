# Architecture

## Containers

```mermaid
flowchart TB
    client([Client])

    subgraph platform[Platform]
        gateway["Gateway Server :8072<br/>Spring Cloud Gateway (WebFlux)"]
        config["Config Server :8071<br/>native profile, configs in the repo"]
        eureka["Eureka Server :8070<br/>service registry"]
    end

    subgraph services[Business services]
        product["Product Service :8081<br/>catalogue, images, stock"]
        cart["Cart Service :8082<br/>carts"]
        order["Order Service :8083<br/>checkout, orders"]
    end

    subgraph infra[Infrastructure, compose profile infra]
        productdb[("Postgres: product_db<br/>role product_service")]
        orderdb[("Postgres: order_db<br/>role order_service")]
        redis[("Redis")]
        minio[("MinIO, S3 API")]
    end

    client -->|"HTTP /api/v1/**"| gateway
    gateway -->|"lb://product-service"| product
    gateway -->|"lb://cart-service"| cart
    gateway -->|"lb://order-service"| order

    cart -->|"GET /api/v1/stocks/availability/{id}"| product
    order -->|"GET /api/v1/stocks/availability/{id}<br/>POST /api/v1/stocks/reserve"| product
    order -->|"GET, DELETE /api/v1/carts/{id}"| cart

    product --> productdb
    product --> minio
    cart --> redis
    order --> orderdb
```

- **Gateway** has explicit routes for the public API only. `/api/v1/stocks/**` is internal: Cart and Order
  call the product service directly, without the gateway.
- **Service-to-service calls** are HTTP Service Clients (`@HttpExchange` interfaces). The client group name
  is the Eureka service id, Spring Cloud LoadBalancer resolves it to an instance. Each call goes through
  a `*Gateway` bean with Resilience4j `@Retry` and `@CircuitBreaker` (see [ADR 0004](adr/0004-synchronous-calls-with-resilience4j.md)).
- **Configuration**: every service imports `configserver:` on start; the config files live in
  `ConfigServer/src/main/resources/config` (see [ADR 0003](adr/0003-config-server-and-eureka.md)).
- **Data**: each service owns its storage, nobody reads another service's database
  (see [ADR 0002](adr/0002-database-per-service.md)).

## Observability

```mermaid
flowchart LR
    services["All Spring services<br/>(observability module)"] -->|"OTLP/HTTP :4318<br/>traces, metrics, logs"| collector

    subgraph lgtm["otel-lgtm, compose profile observability"]
        collector[OpenTelemetry Collector]
        collector --> tempo[(Tempo<br/>traces)]
        collector --> prometheus[(Prometheus<br/>metrics)]
        collector --> loki[(Loki<br/>logs)]
        tempo & prometheus & loki --> grafana["Grafana :3000"]
    end
```

- **Traces:** Micrometer Observation with the OpenTelemetry bridge. The W3C `traceparent` header goes through the
  gateway and the HTTP Service Clients, so a checkout is one trace with spans of the gateway, the services, SQL
  queries (`datasource-micrometer`) and Redis commands. A trace starts only with an incoming request;
  `/actuator/**` and `/eureka/**` are not observed.
- **Logs:** JSON (ECS) in the container output, and the same records over OTLP into Loki with `trace_id` and
  `span_id`. In Grafana a trace opens its logs and a log line opens its trace.
- **Metrics:** Micrometer pushes over OTLP every 15 s: HTTP server and client, JVM, connection pools, SQL queries,
  Resilience4j, and the business metrics `orders_created_total`, `order_checkout_duration_seconds` (by `outcome`) and
  `stock_reservation_failed_total` (by `reason`). Latency histograms carry exemplars: a point on a graph opens its
  trace in Tempo.
- **Dashboard and alerts:** `nanoMarket Overview & Checkout` and four alert rules are provisioned from
  `docker/grafana/`. `docker compose run --rm k6` generates the load to watch them.

See [ADR 0008](adr/0008-opentelemetry-and-grafana-lgtm.md).

## Checkout

`POST /api/v1/orders {customerId}`. The cart id is the customer id.

```mermaid
sequenceDiagram
    autonumber
    actor C as Client
    participant G as Gateway
    participant O as Order Service
    participant CS as Cart Service
    participant P as Product Service
    participant DB as order_db

    C->>G: POST /api/v1/orders
    G->>O: POST /api/v1/orders
    O->>CS: GET /api/v1/carts/{customerId} (retry)
    alt cart is empty
        O-->>C: 422 Unprocessable Entity
    end
    loop every cart item
        O->>P: GET /api/v1/stocks/availability/{productId} (retry)
        P-->>O: quantity, price
    end
    alt not enough stock
        O-->>C: 409 Conflict
    end
    O->>P: POST /api/v1/stocks/reserve (no retry: not idempotent)
    Note over P: one transaction, rows locked in id order:<br/>UPDATE product SET quantity = quantity - q<br/>WHERE id = ? AND quantity >= q
    alt someone bought it first
        P-->>O: 409, nothing reserved
        O-->>C: 409 Conflict
    end
    O->>CS: DELETE /api/v1/carts/{customerId} (retry)
    O->>DB: INSERT order and items
    O-->>C: 200 order
```

A neighbour that is down or answers 5xx gives the client 502; while its circuit breaker is open, 503.

## Known limitations

These are deliberate for now and are solved in later stages of the [roadmap](../plan/ROADMAP.md):

- **No distributed transaction.** If clearing the cart or saving the order fails after the reservation,
  the stock stays reserved without an order. Stage 2 replaces the synchronous checkout with a saga and
  compensations, Stage 3 adds a transactional outbox.
- **No authentication.** `customerId` and `cartId` come from the client. Stage 6 takes the customer from a JWT
  issued by Keycloak.
- **Image links are internal** (`http://minio:9000/...`) and the bucket is private: the links need presigned URLs
  or public read access through the gateway.
- **Discovery lag.** Right after a (re)start a service may not see its neighbours yet and answers 503 for a few
  seconds: Eureka and LoadBalancer caches are shortened to 5 s for Compose. Stage 8 replaces Eureka with
  Kubernetes services.

## Target architecture

```mermaid
flowchart TB
    client([Client]) -->|login| keycloak[Keycloak]
    client -->|JWT| gateway[Gateway]
    gateway --> core
    gateway --> views
    gateway --> assistant

    subgraph core[Core services: checkout as a saga]
        product[product-service]
        cart[cart-service]
        order[order-service]
    end

    core <-->|"outbox, Debezium, Avro"| kafka{{Kafka + Schema Registry}}
    kafka --> views

    subgraph views[Built from events]
        search[search-service] --> es[(Elasticsearch)]
        analytics[analytics-service] --> clickhouse[(ClickHouse)]
        activity[activity-service] --> cassandra[(Cassandra / ScyllaDB)]
        notification[notification-service] --> mailpit[(Mailpit)]
    end

    assistant[assistant-service, Spring AI] --> llm[Ollama / cloud LLM]
    assistant -.->|tools| core
    assistant -.->|hybrid search| search

    core & views & assistant -.->|OTLP| lgtm[OTel Collector, Grafana LGTM]
```

Details and order of the stages: [plan/ROADMAP.md](../plan/ROADMAP.md).
