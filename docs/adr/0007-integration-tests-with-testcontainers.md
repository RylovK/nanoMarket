# 0007. Integration tests on Testcontainers with production configuration

- **Status:** Accepted
- **Date:** 2026-12-07

## Context

The only tests were `contextLoads`. The most important behaviour of the shop (no overselling, rollback of a partial
reservation, the number of retries, error codes) depends on a real database, real HTTP calls and the real
configuration of Resilience4j and timeouts, which mocks do not reproduce.

## Decision

- `./mvnw verify` runs unit tests (`*Test`, surefire) and integration tests (`*IT`, failsafe).
- Integration tests start real Postgres, Redis and MinIO with Testcontainers; `@ServiceConnection` wires them into
  Spring. Liquibase creates the schema as in production. The images are read from `docker-compose.yml`
  (`ComposeImages`), so tests and the local environment use the same versions, and a Dependabot update of an image
  in Compose is tested by CI.
- Neighbouring services are stubbed by WireMock. The calls go through the real stack: HTTP Service Client,
  LoadBalancer with a simple discovery client instead of Eureka, Resilience4j.
- Tests run without Config Server and Eureka but with their configuration: the test `application.yml` replaces the
  main one and imports the Config Server sources, which the pom copies to the test classpath.
- API tests use `MockMvcTester`; JaCoCo collects the coverage of both kinds of tests.

## Alternatives

- **H2 or embedded Redis:** different SQL dialect and locking, so the concurrency tests would prove nothing.
- **`spring.cloud.config.enabled=false` with separate test properties:** the `configserver:` import is still
  resolved and fails, and duplicated properties drift from production.
- **Contract tests (Spring Cloud Contract, Pact):** useful when the services are owned by different teams; later.

## Consequences

- Docker is required to run the tests, locally and in CI.
- The tests found real bugs: an extra retry layer of Apache HttpClient and a cart API that rejected quantity 0.
- A full run takes about 1.5 minutes.
