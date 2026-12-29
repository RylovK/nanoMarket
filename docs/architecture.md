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
        order["Order Service :8083<br/>checkout, orders, saga orchestrator"]
    end

    subgraph infra[Infrastructure, compose profile infra]
        productdb[("Postgres: product_db<br/>role product_service")]
        orderdb[("Postgres: order_db<br/>role order_service")]
        redis[("Redis")]
        minio[("MinIO, S3 API")]
        kafka{{"Kafka :9092, KRaft<br/>inventory.commands, inventory.events, order.events"}}
        console["Redpanda Console :8085"]
    end

    client -->|"HTTP /api/v1/**"| gateway
    gateway -->|"lb://product-service"| product
    gateway -->|"lb://cart-service"| cart
    gateway -->|"lb://order-service"| order

    cart -->|"GET /api/v1/stocks/availability/{id}"| product
    order -->|"GET /api/v1/stocks/availability/{id}"| product
    order -->|"GET /api/v1/carts/{id}"| cart

    order <-->|"commands, order events /<br/>inventory events"| kafka
    product <-->|"inventory events /<br/>commands"| kafka
    kafka -->|"order.events"| cart
    console -.-> kafka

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
- **Messages**: the stock is reserved and released and the cart is cleared over Kafka (see [Checkout](#checkout)).
  Topic names and message records live in the shared `EventsContracts` module.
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
  gateway, the HTTP Service Clients and the Kafka record headers, so a checkout is one trace with spans of the gateway,
  the services, the saga messages, SQL queries (`datasource-micrometer`) and Redis commands. A trace starts only with
  an incoming request;
  `/actuator/**` and `/eureka/**` are not observed.
- **Logs:** JSON (ECS) in the container output, and the same records over OTLP into Loki with `trace_id` and
  `span_id`. In Grafana a trace opens its logs and a log line opens its trace.
- **Metrics:** Micrometer pushes over OTLP every 15 s: HTTP server and client, JVM, connection pools, SQL queries,
  Resilience4j, and the business metrics `orders_created_total`, `order_checkout_duration_seconds` (the request, by `outcome`),
  `order_saga_duration_seconds` (from `PENDING` to `confirmed` or `cancelled`) and
  `stock_reservation_failed_total` (by `reason`). Latency histograms carry exemplars: a point on a graph opens its
  trace in Tempo.
- **Dashboard and alerts:** `nanoMarket Overview & Checkout` and four alert rules are provisioned from
  `docker/grafana/`. `docker compose run --rm k6` generates the load to watch them.

See [ADR 0008](adr/0008-opentelemetry-and-grafana-lgtm.md).

## Checkout

`POST /api/v1/orders {customerId}`. The cart id is the customer id.

Order Service checks the cart and the stock over HTTP, saves a `PENDING` order and answers `202 Accepted`.
The rest is an orchestrated saga over Kafka; the client polls `GET /api/v1/orders/{id}`.

```mermaid
sequenceDiagram
    autonumber
    actor C as Client
    participant O as Order Service
    participant K as Kafka
    participant P as Product Service
    participant CS as Cart Service

    C->>O: POST /api/v1/orders (through the gateway)
    O->>CS: GET /api/v1/carts/{customerId} (retry)
    opt cart is empty
        O-->>C: 422 Unprocessable Entity
    end
    loop every cart item
        O->>P: GET /api/v1/stocks/availability/{productId} (retry)
    end
    opt not enough stock
        O-->>C: 409 Conflict
    end
    Note over O: INSERT order, PENDING
    O->>K: order.events: OrderCreatedEvent
    O->>K: inventory.commands: ReserveStockCommand
    O-->>C: 202 Accepted, Location, PENDING

    K->>P: ReserveStockCommand
    Note over P: one transaction, rows locked in id order:<br/>UPDATE product SET quantity = quantity - q<br/>WHERE id = ? AND quantity >= q
    alt reserved
        P->>K: inventory.events: StockReservedEvent
        K->>O: StockReservedEvent
        Note over O: PENDING → CONFIRMED
        O->>K: order.events: OrderConfirmedEvent
        K->>CS: OrderConfirmedEvent
        Note over CS: clear the cart
    else someone bought it first
        P->>K: inventory.events: StockReservationFailedEvent
        K->>O: StockReservationFailedEvent
        Note over O: PENDING → CANCELLED, failureReason
        O->>K: order.events: OrderCancelledEvent
        Note over CS: ignored, the cart is kept
    end
```

Cancelling a confirmed order compensates the reservation:

```mermaid
sequenceDiagram
    autonumber
    actor C as Client
    participant O as Order Service
    participant K as Kafka
    participant P as Product Service

    C->>O: PUT /api/v1/orders/{id} "CANCELLED", or DELETE
    Note over O: CONFIRMED → CANCELLED (DELETED)
    O->>K: inventory.commands: ReleaseStockCommand
    O->>K: order.events: OrderCancelledEvent
    O-->>C: 200 order (204 for DELETE)
    K->>P: ReleaseStockCommand
    Note over P: return the stock
    P->>K: inventory.events: StockReleasedEvent
    K->>O: StockReleasedEvent
```

- **Two styles.** Order Service orchestrates the reservation with commands and replies (`inventory.commands`,
  `inventory.events`). `order.events` are facts for anyone interested: Cart Service reacts to them on its own.
- **Ordering.** The record key is always the order id, so the messages of one order stay in one partition.
- **Timeout.** An order that is `PENDING` for more than 5 minutes is cancelled. If its reservation succeeds
  after that, the stock is released at once.
- **Duplicates** are skipped by event id: a `processed_events` table in Postgres, keys with a TTL of 7 days in Redis.
- **Failures.** A message is retried 3 times and then moved to `<topic>.dlt`; an unreadable one goes there at once.
  While Product Service is down, its commands wait in Kafka.

A neighbour that is down or answers 5xx gives the client 502; while its circuit breaker is open, 503.
If Kafka does not accept the messages, the answer is 503 too, and the timeout cancels the saved order.

## Known limitations

These are deliberate for now and are solved in later stages of the [roadmap](../plan/ROADMAP.md):

- **Dual write.** A service commits to its database and then sends to Kafka. If it crashes in between, the message is
  lost: a `PENDING` order is still cancelled by the timeout, but a lost `ReleaseStockCommand` leaves the stock reserved
  and a lost `OrderConfirmedEvent` leaves the cart full. Stage 3 closes the gap with a transactional outbox.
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
