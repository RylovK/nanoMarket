# CLAUDE.md — nanoMarket

Guidance for AI coding agents working in `D:\Projects\nanoMarket`.

## Project Overview

Educational microservices online store evolving stage by stage according to `plan/ROADMAP.md`.
Current architecture and checkout sequence: `docs/architecture.md`.
Architecture Decision Records: `docs/adr/README.md` (0001–0008).

**Stack:** Java 25 (virtual threads), Spring Boot 4.2.0, Spring Cloud 2026.0.0, **Maven (`./mvnw`)**,
Spring Data JPA, Liquibase, MapStruct + Lombok, Resilience4j, Apache Kafka 4 (KRaft), PostgreSQL 19, Redis 8, MinIO,
OpenTelemetry + Grafana LGTM, Docker Compose, Testcontainers, WireMock, JaCoCo.

**Modules (Maven reactor):**
- `Observability` — shared OpenTelemetry/Micrometer/Logback instrumentation library
- `EventsContracts` — shared Kafka contracts: topic names (`Topics`) and command/event `record`s, no Spring
- `ConfigServer` (`:8071`) — Spring Cloud Config Server (`native` profile, configs in `ConfigServer/src/main/resources/config`)
- `EurekaServer` (`:8070`) — service discovery
- `GatewayServer` (`:8072`) — Spring Cloud Gateway (WebFlux), public entry point `/api/v1/**`
- `ProductService` (`:8081`) — catalogue, images (MinIO), stock & reservation on Kafka commands (`product_db`)
- `CartService` (`:8082`) — shopping carts (Redis), checks stock availability, clears the cart on `OrderConfirmedEvent`
- `OrderService` (`:8083`) — checkout & orders, orchestrator of the order saga (`order_db`)

## Build & Verification Commands

This is a **Maven** project (not Gradle). Prefer the Maven wrapper from the repo root:

- Unit tests only (`*Test`, Surefire): `./mvnw test` (or `.\mvnw.cmd test` on Windows)
- Unit + integration tests (`*Test` + `*IT`, Failsafe, JaCoCo report; requires Docker): `./mvnw verify`
- Single module: `./mvnw -pl ProductService -am test` / `./mvnw -pl ProductService -am verify` (`-am` also builds the shared `Observability` module, which is not installed in the local Maven repository)
- Coverage report: `<module>/target/site/jacoco/index.html` after `./mvnw verify`
- Start infrastructure only (for running services from IDE): `docker compose --profile infra up -d`
- Full stack + smoke test: `docker compose up --build -d --wait` and `./scripts/e2e.sh` (add `GRAFANA_URL=http://localhost:3000` with `observability` profile)

## Architectural Rules & Conventions

Follow all accepted ADRs in `docs/adr/`:

1. **Database per service (ADR-0002):**
   - `ProductService` owns `product_db` (role `product_service`); `OrderService` owns `order_db` (role `order_service`); `CartService` owns Redis.
   - Never query another service's database directly; communicate only via APIs or Kafka messages.
   - Each relational service manages its own Liquibase migrations.
   - Local Compose Postgres is exposed on `localhost:5434` by default (configurable via `POSTGRES_PORT`, not `5432`).

2. **Configuration & secrets (ADR-0003):**
   - Keep all service configs in `ConfigServer/src/main/resources/config`.
   - Use placeholders with Docker defaults for hosts (e.g., `${DB_HOST:postgres}`).
   - Never put default values for secrets in config files and never commit or read `.env`. Add new secret keys to `.env.example`.

3. **Inter-service HTTP calls & Resilience4j (ADR-0004):**
   - Use Spring HTTP Service Clients (`@HttpExchange`) with LoadBalancer and JDK `HttpClient`. Do **not** use OpenFeign or Apache HttpClient 5.
   - Place Resilience4j annotations on public methods of dedicated `*Gateway` beans (`@Retry` outside `@CircuitBreaker`).
   - Retry only idempotent calls on 5xx / network errors. Stock reservation is not an HTTP call: it goes over Kafka (rule 5).
   - Do not count 4xx as circuit-breaker failures.
   - **No fallbacks** — propagate honest RFC 9457 `ProblemDetail` errors (`502` on upstream failure, `503` when circuit is open or no instance is available).
   - Gateway exposes only public API routes (`/api/v1/**`); internal endpoints like `/api/v1/stocks/**` stay off the gateway.

4. **Atomic stock reservation (ADR-0005):**
   - Perform stock check and decrement atomically via conditional `UPDATE ... WHERE id = :id AND quantity >= :q`.
   - Reserve all order items in one transaction ordered by product ID to prevent deadlocks.

5. **Kafka & order saga:**
   - Single-node KRaft broker: `kafka:9092` in Compose, `localhost:9094` from the IDE (`KAFKA_BOOTSTRAP_SERVERS`). Redpanda Console: `http://localhost:8085`.
   - Orchestration: `POST /api/v1/orders` answers `202` with a `PENDING` order; `OrderService` sends `ReserveStockCommand`/`ReleaseStockCommand` to `inventory.commands`, `ProductService` replies in `inventory.events`, the order becomes `CONFIRMED` or `CANCELLED`.
   - Choreography: `order.events` carries facts (`OrderCreatedEvent`, `OrderConfirmedEvent`, `OrderCancelledEvent`); other services react on their own.
   - The record key is always the order ID. Consumers are idempotent by `eventId` (`processed_events` table, or Redis keys with a TTL).
   - Send only after the database commit. A message lost in a crash between the two is a known gap until the Stage 3 outbox.
   - Failed messages: `DefaultErrorHandler` with retries, then `<topic>.dlt` (`Topics.dlt`).

6. **Modern Java & Spring conventions:**
   - Java 25, virtual threads enabled, DTOs as `record`s, MapStruct for mapping, Jakarta Bean Validation on inputs, `ProblemDetail` for HTTP errors.
   - Keep root `pom.xml` as the single source of dependency versions (enforcer forbids duplicate versions).

7. **Docker & Observability (ADR-0006, ADR-0008):**
   - All Spring services share the single root multi-stage `Dockerfile` (`--build-arg MODULE=<ModuleName>`).
   - New services should depend on `my.project:observability` for OTLP traces/metrics/logs.
   - Do **not** add `logback-spring.xml` (breaks Spring Boot ECS console formatting) and do **not** enable `hibernate.show_sql` (breaks JSON logs; SQL is captured via `datasource-micrometer` traces).

8. **Tests (ADR-0007):**
   - Unit tests: `*Test`; integration tests: `*IT`.
   - Integration tests use real Testcontainers (`@ServiceConnection`, images read from `docker-compose.yml` via `ComposeImages`), WireMock for neighbouring services, real ConfigServer YAML files, and `MockMvcTester`. Do not replace Postgres/Redis with H2 or embedded fakes.

9. **Documentation:**
   - Significant architectural decisions get a new ADR in `docs/adr/` (use `docs/adr/template.md`) and updates to `docs/architecture.md` if topology changes.

## Git & Agent Workflow Rules

- **Never commit or mutate git history:** do not run `git commit`, `git push`, `git tag`, `git rebase`, `git merge`, or `git reset --hard`. Leave all changes uncommitted in the working tree for the user to inspect and commit.
- Keep edits focused on the assigned task; avoid unrelated formatting churn.
