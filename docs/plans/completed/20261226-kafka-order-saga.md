# Stage 2.1: Apache Kafka (KRaft), Events Contracts, and Orchestrated Order Saga

## Overview

Implement **step 2.1** of `plan/ROADMAP.md` — migrate synchronous HTTP checkout to a production-grade **hybrid event-driven architecture** on Apache Kafka (KRaft):
1. **Orchestrated Checkout Saga inside `OrderService`:**
   - `POST /api/v1/orders` reads the customer's cart and current product prices, saves the order in `PENDING` status (`@Version` optimistic locking, domain state transitions without Spring State Machine), sends `ReserveStockCommand` to `inventory.commands` + `OrderCreatedEvent` to `order.events` (key = `orderId`), and returns **`202 Accepted`**.
   - `ProductService` consumes `inventory.commands` idempotently (`processed_events`), atomically reserves or releases stock in one DB transaction, and replies on `inventory.events` (`StockReservedEvent`, `StockReservationFailedEvent`, `StockReleasedEvent`).
   - `OrderService` consumes `inventory.events` idempotently (`processed_events`), transitions `PENDING → CONFIRMED` or `CANCELLED`, records `order_saga_duration_seconds` (`outcome = confirmed | cancelled`), and publishes `OrderConfirmedEvent` or `OrderCancelledEvent` to `order.events`.
   - **Compensations & race handling:** cancelling a `CONFIRMED` order sends `ReleaseStockCommand`; if a late `StockReservedEvent` arrives for an order already cancelled manually or by the `@Scheduled` pending-order timeout job, `OrderService` automatically emits a compensating `ReleaseStockCommand`.
2. **Choreographed Cart Cleanup in `CartService`:**
   - `CartService` consumes `order.events` and clears the customer's Redis cart idempotently upon `OrderConfirmedEvent` (preserving the cart when an order fails reservation).
3. **Reliability & End-to-End Traceability:**
   - Idempotent producers (`acks=all`, `enable.idempotence=true`), `ErrorHandlingDeserializer` + `JacksonJsonDeserializer` (`spring-kafka 4.x`), `DefaultErrorHandler` with `ExponentialBackOff` + `DeadLetterPublishingRecoverer` (`<topic>.dlt`), and Micrometer Kafka Observation (`observation-enabled=true`) so one distributed trace spans HTTP → Kafka → Postgres/Redis in Tempo.

*(Step 2.2 will follow with `NotificationService` + Mailpit, compacted `product.events`, Kafka consumer-lag Grafana panels, and ADR 0009.)*

## Context (from discovery)

- **Existing services & conventions:**
  - `OrderService` (`order_db`, UUID entity IDs in `BaseEntity`), `ProductService` (`product_db`, `Long` entity IDs, atomic `ProductRepository.decreaseStock` ordered by `productId`), `CartService` (Redis).
  - `Observability`: `IncomingRequestSampler` already samples root `SpanKind.SERVER` and `SpanKind.CONSUMER` spans and follows parent trace headers (`traceparent`), so enabling `spring.kafka.template.observation-enabled=true` and `spring.kafka.listener.observation-enabled=true` bridges HTTP and Kafka spans automatically.
  - **Spring Boot 4.2 / Spring Kafka 4.x note:** use `org.springframework.kafka.support.serializer.JacksonJsonSerializer` and `JacksonJsonDeserializer` (not deprecated `JsonSerializer`/`JsonDeserializer`) wrapped in `ErrorHandlingDeserializer` on consumers, with `spring.json.trusted.packages: my.project.events`.
  - **Testcontainers 2.x note:** `ComposeImages.image("kafka")` reads the exact image tag from root `docker-compose.yml`; use `org.testcontainers:testcontainers-kafka` (`org.testcontainers.kafka.KafkaContainer`) with `@ServiceConnection` and `org.awaitility:awaitility` for asynchronous assertions.

## Development Approach

- **Testing approach:** Regular (focused code change + unit and Testcontainers integration tests in every task).
- **Multi-agent workflow:** Antigravity orchestrates and reviews; Claude Code executes tasks sequentially in `D:\Projects\nanoMarket` with `no_commits: true`.
- **CRITICAL: Never create git commits.** Leave all changes uncommitted in the working tree for user review.
- Keep DB `@Transactional` boundaries narrow. Note: on Stage 2, Kafka sends execute synchronously (`.get(...)`) right after/around DB persistence; full atomic dual-write elimination via Transactional Outbox + Debezium is explicitly scoped for **Stage 3**.
- Every intermediate task must compile and pass its module's unit + integration tests before advancing.

## Testing Strategy

- **Unit tests (`*Test`, Surefire):**
  - `EventsContracts` serialization/validation sanity tests.
  - `OrderEntityTest` & `OrderSagaServiceTest` / `CheckoutServiceImplTest`: verify state-machine transitions (`PENDING → CONFIRMED/CANCELLED`, late `StockReservedEvent` on `CANCELLED` order → compensating `ReleaseStockCommand`, `CONFIRMED → CANCELLED` → `ReleaseStockCommand`, pending timeout, metrics `orders.created`, `order.checkout.duration`, `order.saga.duration`).
  - `InventoryCommandHandlerTest` & `ProductServiceImplTest`: verify `releaseProducts` ordering, idempotency skip, business rejection (`OutOfStockException` / `EntityNotFoundException` → `StockReservationFailedEvent` without throwing to retry handler).
  - `OrderEventsCartListenerTest`: verify cart cleared on `OrderConfirmedEvent`, untouched on `OrderCancelledEvent`, deduplicated by `eventId`.
- **Integration tests (`*IT`, Failsafe + Testcontainers Postgres/Redis/Kafka + WireMock + Awaitility):**
  - `InventoryCommandsIT` (`ProductService`): real Postgres + real Kafka (`@ServiceConnection`), concurrent `ReserveStockCommand` race (no overselling), duplicate `eventId` idempotency, `ReleaseStockCommand` compensation, poison-pill JSON routed to `inventory.commands.dlt`.
  - `CheckoutIT` / `OrderSagaIT` (`OrderService`): real Postgres + real Kafka + WireMock Cart/Product availability, full async `202 PENDING → CONFIRMED` and `CANCELLED` flows, compensation on `DELETE /api/v1/orders/{id}`, late `StockReservedEvent` compensation, pending timeout job, metrics verification.
  - `OrderEventsCartIT` (`CartService`): real Redis + real Kafka, `OrderConfirmedEvent` clears cart once and duplicate delivery does not wipe a newly created cart.
- **End-to-end & Load test (`scripts/e2e.sh`, `scripts/k6-checkout.js`):**
  - Updated for `202 Accepted` + async polling to `CONFIRMED`, order cancellation returning stock (`3 → 5`), and Tempo trace spanning `gateway-server`, `order-service`, `product-service`, and `cart-service` across Kafka.

## Progress Tracking

- Mark completed items with `[x]` immediately when done.
- Add newly discovered tasks with `[+]` prefix and blockers with `[!]` prefix.

## Solution Overview & Technical Details

### 1. Topics & Message Contracts (`EventsContracts` module, package `my.project.events`)

All keys are `String` (`orderId.toString()`), 3 partitions per topic in Compose (`replicationFactor = 1` locally):

| Topic | Key | Record Types (`my.project.events`) | Producer → Consumers |
|---|---|---|---|
| `inventory.commands` | `orderId` | `ReserveStockCommand(UUID eventId, UUID orderId, List<StockItem> items, Instant occurredAt)`<br>`ReleaseStockCommand(UUID eventId, UUID orderId, List<StockItem> items, Instant occurredAt)` | `order-service` → `product-service` |
| `inventory.events` | `orderId` | `StockReservedEvent(UUID eventId, UUID orderId, Instant occurredAt)`<br>`StockReservationFailedEvent(UUID eventId, UUID orderId, String reason, Instant occurredAt)`<br>`StockReleasedEvent(UUID eventId, UUID orderId, Instant occurredAt)` | `product-service` → `order-service` |
| `order.events` | `orderId` | `OrderCreatedEvent(UUID eventId, UUID orderId, Long customerId, List<OrderLine> items, BigDecimal total, Instant occurredAt)`<br>`OrderConfirmedEvent(UUID eventId, UUID orderId, Long customerId, List<OrderLine> items, BigDecimal total, Instant occurredAt)`<br>`OrderCancelledEvent(UUID eventId, UUID orderId, Long customerId, String reason, Instant occurredAt)` | `order-service` → `cart-service` *(+ `notification-service`, ClickHouse, Cassandra in later steps)* |

Dead-letter topics: `inventory.commands.dlt`, `inventory.events.dlt`, `order.events.dlt` (key + original headers preserved by `DeadLetterPublishingRecoverer`).

### 2. Order Domain State Machine (`OrderEntity`)

```
          POST /api/v1/orders (202 Accepted)
                         │
                         ▼
                     [PENDING]
          ┌──────────────┴──────────────┐
   StockReservedEvent         StockReservationFailedEvent /
          │                   DELETE /orders/{id} / Timeout
          ▼                             ▼
     [CONFIRMED]                   [CANCELLED]
          │                             ▲
          └─── DELETE /orders/{id} ─────┘
               (+ ReleaseStockCommand)
```
- **Late-reservation race rule:** if `StockReservedEvent` arrives when the order is already `CANCELLED` (cancelled manually or timed out while `ReserveStockCommand` was in flight), the order stays `CANCELLED` and `OrderService` immediately sends `ReleaseStockCommand`.

---

## Implementation Steps

### Task 1: Add Kafka (KRaft) & Redpanda Console to Docker Compose and Create `EventsContracts` Module

**Files:**
- Create: `EventsContracts/pom.xml`
- Create: `EventsContracts/src/main/java/my/project/events/Topics.java`
- Create: `EventsContracts/src/main/java/my/project/events/StockItem.java`
- Create: `EventsContracts/src/main/java/my/project/events/OrderLine.java`
- Create: `EventsContracts/src/main/java/my/project/events/ReserveStockCommand.java`
- Create: `EventsContracts/src/main/java/my/project/events/ReleaseStockCommand.java`
- Create: `EventsContracts/src/main/java/my/project/events/StockReservedEvent.java`
- Create: `EventsContracts/src/main/java/my/project/events/StockReservationFailedEvent.java`
- Create: `EventsContracts/src/main/java/my/project/events/StockReleasedEvent.java`
- Create: `EventsContracts/src/main/java/my/project/events/OrderCreatedEvent.java`
- Create: `EventsContracts/src/main/java/my/project/events/OrderConfirmedEvent.java`
- Create: `EventsContracts/src/main/java/my/project/events/OrderCancelledEvent.java`
- Create: `EventsContracts/src/test/java/my/project/events/EventsContractsSerializationTest.java`
- Create: `EventsContracts/src/main/java/my/project/events/Checks.java` (package-private validation helper)
- Modify: `pom.xml`
- Modify: `docker-compose.yml`

- [x] Register `EventsContracts` (`my.project:events-contracts`) in root `pom.xml` (`<modules>` and `<dependencyManagement>`). No `Dockerfile` edit was needed: it already copies the whole reactor (`COPY . .`)
- [x] Implement `Topics` constants and immutable Java `record` contracts (`StockItem`, `OrderLine`, commands, and events) with compact constructor validation (`Objects.requireNonNull`, non-empty items where applicable)
- [x] Add `kafka` (`apache/kafka:4.x` in single-node KRaft mode, `profiles: [ infra ]`, internal listener `kafka:9092` + host listener `localhost:${KAFKA_PORT:-9094}`, readiness healthcheck) and `kafka-ui` (`redpandadata/console:v3.x`, `profiles: [ infra ]`, port `8085:8080`) to `docker-compose.yml`
- [x] Write `EventsContractsSerializationTest` verifying JSON round-trip and validation of all commands and events
- [x] Run `./mvnw -pl EventsContracts test` and verify `docker compose --profile infra up -d --wait kafka kafka-ui` starts cleanly — must pass before Task 2

### Task 2: Configure Shared Spring Kafka Defaults & Observability in `ConfigServer`

**Files:**
- Modify: `ConfigServer/src/main/resources/config/application.yml`
- Modify: `ConfigServer/src/main/resources/config/product-service.yml`
- Modify: `ConfigServer/src/main/resources/config/order-service.yml`
- Modify: `ConfigServer/src/main/resources/config/cart-service.yml`

- [x] Add shared `spring.kafka.*` defaults in `ConfigServer/src/main/resources/config/application.yml`: `bootstrap-servers: ${KAFKA_BOOTSTRAP_SERVERS:kafka:9092}`, idempotent producer (`acks: all`, `JacksonJsonSerializer`), `ErrorHandlingDeserializer` delegating to `StringDeserializer` / `JacksonJsonDeserializer` with `spring.json.trusted.packages: my.project.events`, `auto-offset-reset: earliest`, `enable-auto-commit: false`, and `template.observation-enabled: true` + `listener.observation-enabled: true`
- [x] Enable `management.metrics.distribution.percentiles-histogram.order.saga.duration: true` in `ConfigServer/src/main/resources/config/application.yml`
- [x] Set explicit `spring.kafka.consumer.group-id` (`product-service`, `order-service`, `cart-service`) and saga settings (`order.saga.pending-timeout: 5m`, `order.saga.timeout-check-delay: 30s`) in the per-service Config Server YAML files
- [x] Run `./mvnw -pl ConfigServer -am test` — must pass before Task 3

### Task 3: Implement Stock Reservation/Release Commands, Idempotency & DLT in `ProductService`

> **JPA skill required (spring-data-jpa).** Before writing any entity or transactional code: activate the `spring-data-jpa` skill and verify explicit `@Table`/`@Column` annotations, proxy-safe `equals`/`hashCode`, narrow `@Transactional` boundaries, and Liquibase migrations.

**Files:**
- Modify: `ProductService/pom.xml`
- Modify: `ProductService/src/main/resources/db/changelog/db.changelog-master.yaml`
- Create: `ProductService/src/main/java/my/project/productservice/entity/ProcessedEvent.java`
- Create: `ProductService/src/main/java/my/project/productservice/repository/ProcessedEventRepository.java`
- Modify: `ProductService/src/main/java/my/project/productservice/repository/ProductRepository.java`
- Modify: `ProductService/src/main/java/my/project/productservice/service/ProductService.java`
- Modify: `ProductService/src/main/java/my/project/productservice/service/impl/ProductServiceImpl.java`
- Modify: `ProductService/src/main/java/my/project/productservice/controller/StockController.java`
- Create: `ProductService/src/main/java/my/project/productservice/config/KafkaConfig.java`
- Create: `ProductService/src/main/java/my/project/productservice/messaging/InventoryCommandHandler.java` (transactional part of the commands)
- Create: `ProductService/src/main/java/my/project/productservice/messaging/InventoryCommandsListener.java`
- Modify: `ProductService/src/main/java/my/project/productservice/exception/GlobalExceptionHandler.java`
- Modify: `ProductService/src/test/resources/application.yml` (listener concurrency)
- Modify: `ConfigServer/src/main/resources/config/application.yml` (`spring.json.remove.type.headers: false`, so dead-lettered records keep their type)
- Modify: `ProductService/src/test/java/my/project/productservice/TestcontainersConfiguration.java`
- Modify: `ProductService/src/test/java/my/project/productservice/service/impl/ProductServiceImplTest.java`
- Create: `ProductService/src/test/java/my/project/productservice/messaging/InventoryCommandsListenerTest.java`
- Create: `ProductService/src/test/java/my/project/productservice/InventoryCommandsIT.java`

- [x] Add `my.project:events-contracts`, `spring-boot-starter-kafka`, and test dependencies (`org.testcontainers:testcontainers-kafka`, `org.awaitility:awaitility`) to `ProductService/pom.xml`
- [x] Add Liquibase changeset creating `processed_events` (`event_id UUID PRIMARY KEY`, `processed_at TIMESTAMP NOT NULL`) and create `ProcessedEvent` entity + repository
- [x] Add atomic `increaseStock` query to `ProductRepository` and `releaseProducts(List<ProductReservationRequest>)` (sorted by `productId`) to `ProductService` / `ProductServiceImpl`; remove obsolete synchronous `POST /api/v1/stocks/reserve` endpoint from `StockController` (keep `GET /api/v1/stocks/availability/{id}` and update `StockReservationIT` / `ProductApiIT` if affected)
- [x] Add `KafkaConfig` (topics `inventory.commands`, `inventory.events`, `.dlt` + `DefaultErrorHandler` with `DeadLetterPublishingRecoverer`, exponential backoff, and non-retryable deserialization/argument exceptions) and `InventoryCommandsListener` (`@KafkaListener(topics = Topics.INVENTORY_COMMANDS)` with `@KafkaHandler` for `ReserveStockCommand` and `ReleaseStockCommand`, recording `ProcessedEvent` atomically with stock changes and emitting `StockReservedEvent` / `StockReservationFailedEvent` / `StockReleasedEvent` to `inventory.events`)
- [x] Update `ProductServiceImplTest` for `releaseProducts` and add `InventoryCommandsIT` (Testcontainers Postgres + Kafka: happy-path reservation, concurrent race without overselling, duplicate `eventId` idempotency, `ReleaseStockCommand` compensation, poison-pill message routed to `inventory.commands.dlt`)
- [x] Run `./mvnw -pl ProductService -am verify` — must pass before Task 4

### Task 4: Implement Order Saga Orchestrator, Compensations, Timeout & Metrics in `OrderService`

> **JPA skill required (spring-data-jpa).** Before writing any entity or transactional code: activate the `spring-data-jpa` skill and verify explicit `@Table`/`@Column` annotations, proxy-safe `equals`/`hashCode`, narrow `@Transactional` boundaries, and Liquibase migrations.

**Files:**
- Modify: `OrderService/pom.xml`
- Modify: `OrderService/src/main/resources/db/changelog/db.changelog-master.yaml`
- Modify: `OrderService/src/main/java/my/project/orderservice/entity/OrderEntity.java`
- Create: `OrderService/src/main/java/my/project/orderservice/entity/ProcessedEvent.java`
- Create: `OrderService/src/main/java/my/project/orderservice/repository/ProcessedEventRepository.java`
- Modify: `OrderService/src/main/java/my/project/orderservice/repository/OrderRepository.java`
- Modify: `OrderService/src/main/java/my/project/orderservice/dto/OrderDTO.java`
- Modify: `OrderService/src/main/java/my/project/orderservice/client/CartClient.java`
- Modify: `OrderService/src/main/java/my/project/orderservice/client/CartGateway.java`
- Modify: `OrderService/src/main/java/my/project/orderservice/client/ProductClient.java`
- Modify: `OrderService/src/main/java/my/project/orderservice/client/ProductGateway.java`
- Modify: `OrderService/src/main/java/my/project/orderservice/service/ProductReservationService.java`
- Modify: `OrderService/src/main/java/my/project/orderservice/service/impl/ProductReservationServiceImpl.java`
- Modify: `OrderService/src/main/java/my/project/orderservice/service/OrderService.java`
- Modify: `OrderService/src/main/java/my/project/orderservice/service/impl/OrderServiceImpl.java`
- Modify: `OrderService/src/main/java/my/project/orderservice/service/impl/CheckoutServiceImpl.java`
- Modify: `OrderService/src/main/java/my/project/orderservice/controller/OrderController.java`
- Create: `OrderService/src/main/java/my/project/orderservice/config/KafkaConfig.java`
- Create: `OrderService/src/main/java/my/project/orderservice/messaging/OrderSagaPublisher.java`
- Create: `OrderService/src/main/java/my/project/orderservice/messaging/InventoryEventsListener.java`
- Create: `OrderService/src/main/java/my/project/orderservice/messaging/SagaMessage.java`
- Create: `OrderService/src/main/java/my/project/orderservice/service/OrderSagaService.java` (orchestrator: metrics and messages after the commit; also status changes and deletion, moved from `OrderService`)
- Create: `OrderService/src/main/java/my/project/orderservice/service/OrderTransitionService.java`, `OrderTransition.java` (database part of the saga)
- Create: `OrderService/src/main/java/my/project/orderservice/config/SchedulingConfig.java`
- Create: `OrderService/src/main/java/my/project/orderservice/exception/OrderStatusConflictException.java`
- Modify: `OrderService/src/main/java/my/project/orderservice/exception/GlobalExceptionHandler.java`
- Delete: `OrderService/src/main/java/my/project/orderservice/dto/ProductReservationRequest.java`
- Modify: `ConfigServer/src/main/resources/config/order-service.yml` (`open-in-view: false`)
- Create: `OrderService/src/main/java/my/project/orderservice/service/PendingOrderTimeoutScheduler.java`
- Modify: `OrderService/src/test/java/my/project/orderservice/TestcontainersConfiguration.java`
- Modify: `OrderService/src/test/java/my/project/orderservice/service/impl/ProductReservationServiceImplTest.java`
- Modify: `OrderService/src/test/java/my/project/orderservice/service/impl/CheckoutServiceImplTest.java`
- Create: `OrderEntityTest`, `OrderSagaPublisherTest`, `OrderSagaServiceTest`, `PendingOrderTimeoutSchedulerTest` in `OrderService/src/test/java/my/project/orderservice`
- Modify: `OrderService/src/test/java/my/project/orderservice/CheckoutIT.java`

- [x] Add `my.project:events-contracts`, `spring-boot-starter-kafka`, and test dependencies (`org.testcontainers:testcontainers-kafka`, `org.awaitility:awaitility`) to `OrderService/pom.xml`
- [x] Add Liquibase changesets in `OrderService`: add `version BIGINT NOT NULL DEFAULT 0` and `failure_reason VARCHAR(255)` to `order_entity`, migrate any legacy `CREATED` default semantics to `PENDING`/`CONFIRMED`, and create `processed_events` (`event_id UUID PRIMARY KEY`, `processed_at TIMESTAMP NOT NULL`)
- [x] Update `OrderEntity` with `@Version private Long version`, `failureReason`, statuses `PENDING` and `CONFIRMED` (default `PENDING`), and clean domain transition methods (`confirm()`, `cancel(String reason)` rejecting cancellation of `SHIPPED`/`DELIVERED` with a conflict exception); expose `failureReason` in `OrderDTO`
- [x] Remove synchronous HTTP `reserveProducts` and `clearCart` from `OrderService` clients/reservation builder (turns into cart + availability/price builder), update `CheckoutServiceImpl` to persist `PENDING` order, publish `ReserveStockCommand` + `OrderCreatedEvent`, and update `OrderController.createOrder` to return **`202 Accepted`** (`Location: /api/v1/orders/{id}`)
- [x] Implement `InventoryEventsListener` (`inventory.events`), `OrderService` cancellation compensation (`DELETE /api/v1/orders/{id}` or `CANCELLED` status update emitting `OrderCancelledEvent` + `ReleaseStockCommand` if previously `CONFIRMED`, plus automatic `ReleaseStockCommand` when late `StockReservedEvent` arrives for an already `CANCELLED` order), `PendingOrderTimeoutScheduler`, and `order.saga.duration` timer (`outcome = confirmed | cancelled`)
- [x] Update unit tests and `CheckoutIT` (Testcontainers Postgres + Kafka + WireMock: `202 PENDING → CONFIRMED` + `OrderConfirmedEvent`, `StockReservationFailedEvent → CANCELLED` + `OrderCancelledEvent`, cancellation compensation `ReleaseStockCommand`, late-reservation race compensation, pending timeout, and business/saga metrics)
- [x] Run `./mvnw -pl OrderService -am verify` — must pass before Task 5

### Task 5: Implement Choreographed Cart Cleanup on `OrderConfirmedEvent` in `CartService`

**Files:**
- Modify: `CartService/pom.xml`
- Create: `CartService/src/main/java/my/project/cartservice/config/KafkaConfig.java`
- Create: `CartService/src/main/java/my/project/cartservice/messaging/OrderEventsListener.java`
- Modify: `CartService/src/test/java/my/project/cartservice/TestcontainersConfiguration.java`
- Create: `CartService/src/test/java/my/project/cartservice/messaging/OrderEventsListenerTest.java`
- Create: `CartService/src/test/java/my/project/cartservice/OrderEventsCartIT.java`

- [x] Add `my.project:events-contracts`, `spring-boot-starter-kafka`, and test dependencies (`org.testcontainers:testcontainers-kafka`, `org.awaitility:awaitility`) to `CartService/pom.xml`
- [x] Implement `KafkaConfig` (`DefaultErrorHandler` + DLT) and `OrderEventsListener` (`@KafkaListener(topics = Topics.ORDER_EVENTS)`): on `OrderConfirmedEvent`, deduplicate via a Redis key (`cart:processed-event:{eventId}` with 7-day TTL), call `cartService.clearCart(event.customerId())` and only then set the key (not `SETNX` first: a retry after a failed cleanup must not be skipped); ignore other `order.events` payloads via `@KafkaHandler(isDefault = true)`
- [x] Write `OrderEventsListenerTest` (unit) and `OrderEventsCartIT` (Testcontainers Redis + Kafka: `OrderConfirmedEvent` clears cart, `OrderCancelledEvent` leaves cart intact, duplicate `OrderConfirmedEvent` does not wipe a newly populated cart)
- [x] Run `./mvnw -pl CartService -am verify` — must pass before Task 6

### Task 6: Update `scripts/e2e.sh`, `scripts/k6-checkout.js`, Docs & Full Verification

**Files:**
- Modify: `docker-compose.yml`
- Modify: `scripts/e2e.sh`
- Modify: `scripts/k6-checkout.js`
- Modify: `CLAUDE.md`
- Modify: `docs/architecture.md`
- Modify: `README.md`
- Modify: `docker/grafana/dashboards/nanomarket-overview.json` (panel descriptions only)

- [x] Wire `depends_on: kafka: condition: service_healthy` for `product-service`, `cart-service`, and `order-service` in `docker-compose.yml`
- [x] Update `scripts/e2e.sh` for async saga checkout: expect `202` (`PENDING`) on `POST /orders`, poll `GET /orders/$ORDER_ID` until `CONFIRMED`, poll `GET /carts/$CUSTOMER_ID` until empty, verify second customer's racing/insufficient order reaches `409` or `CANCELLED`, test order cancellation returning stock (`3 → 5`), and verify in Tempo that the single `$TRACE_ID` spans `gateway-server`, `order-service`, `product-service`, and `cart-service` across Kafka
- [x] Update `scripts/k6-checkout.js` for `202 Accepted` async saga semantics (including flash-sale contention where concurrent orders are accepted `202` and losers settle as `CANCELLED` while `stock_reservation_failed_total` increments in `ProductService`)
- [x] Update `CLAUDE.md`, `docs/architecture.md` (checkout sequence diagram), and `README.md` to reflect Kafka KRaft, Redpanda Console (`:8085`), and the async `202` orchestrated saga
- [x] Run full reactor `./mvnw verify`, rebuild Compose stack (`docker compose --profile infra --profile apps --profile observability up --build -d --wait`), run `GRAFANA_URL=http://localhost:3000 ./scripts/e2e.sh` and `VUS=15 DURATION=15s docker compose run --rm k6`, check clean IDE diagnostics, and move completed plan to `docs/plans/completed/20261226-kafka-order-saga.md` (leave uncommitted)

## Post-Completion

**Manual exploration:**
- Open **Redpanda Console** at `http://localhost:8085` after running `e2e.sh` or `k6` to inspect `inventory.commands`, `inventory.events`, and `order.events` partitions, keys (`orderId`), and W3C `traceparent` headers.
- Open **Grafana → Explore → Tempo** at `http://localhost:3000` and open an order trace to see the single waterfall spanning HTTP Gateway → OrderService → Kafka (`inventory.commands`) → ProductService → Kafka (`inventory.events` & `order.events`) → OrderService & CartService.
- Proceed to **Stage 2.2** (`NotificationService` + Mailpit, compacted `product.events`, Kafka lag & saga duration Grafana panels, ADR 0009).
