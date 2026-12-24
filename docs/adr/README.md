# Architecture Decision Records

An ADR records one significant decision: the context, the decision and its consequences. ADRs are not edited
after acceptance: a changed decision gets a new ADR that supersedes the old one.

To add one, copy [template.md](template.md) to `NNNN-short-title.md` with the next number.

| # | Decision | Status |
|---|---|---|
| [0001](0001-record-architecture-decisions.md) | Record architecture decisions | Accepted |
| [0002](0002-database-per-service.md) | A database and a role per service | Accepted |
| [0003](0003-config-server-and-eureka.md) | Config Server with configs in the repository, Eureka until Kubernetes | Accepted |
| [0004](0004-synchronous-calls-with-resilience4j.md) | Synchronous calls with Resilience4j, no fallbacks, no retry of reservations | Accepted |
| [0005](0005-atomic-stock-reservation.md) | Stock reservation with a conditional UPDATE | Accepted |
| [0006](0006-single-multi-stage-dockerfile.md) | One multi-stage Dockerfile for all modules | Accepted |
| [0007](0007-integration-tests-with-testcontainers.md) | Integration tests on Testcontainers with production configuration | Accepted |
| [0008](0008-opentelemetry-and-grafana-lgtm.md) | OpenTelemetry over OTLP into Grafana LGTM | Accepted |
