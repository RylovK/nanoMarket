# 0003. Config Server with configs in the repository, Eureka until Kubernetes

- **Status:** Accepted
- **Date:** 2026-12-07

## Context

The services read their configuration from Spring Cloud Config Server, which used an external Git repository.
That repository had drifted from the code (it matched an unmerged branch), and partial copies inside
the Config Server module pointed to `localhost`. Secrets were committed in plain text. Services found each other
through Eureka.

## Decision

- Config Server runs with the `native` profile and serves `ConfigServer/src/main/resources/config`: configuration
  changes in the same pull request as the code that needs them.
- Hosts are placeholders with Docker defaults (`${DB_HOST:postgres}`), so the same files work in Compose and,
  with environment variables, from the IDE.
- Secrets have no defaults in the configs. They live in a git-ignored `.env` (template `.env.example`); Compose
  passes them to the containers and fails with a clear message when one is missing.
- Eureka and Spring Cloud LoadBalancer stay for Docker Compose. In Kubernetes (Stage 8) they are switched off by a
  profile and replaced by Services and ConfigMaps.

## Alternatives

- **Keep the external config repository:** independent config releases are not needed in a monorepo, and the drift
  showed the cost.
- **No Config Server, `application.yml` per service:** simpler, but common settings (virtual threads, Actuator,
  error format) would be copied into every service.
- **Consul instead of Eureka and Config Server:** another component to learn with no gain before Kubernetes.

## Consequences

- One place to read the whole configuration, and the integration tests use the same files
  ([ADR 0007](0007-integration-tests-with-testcontainers.md)).
- Config Server and Eureka start before everything else; readiness healthchecks order the startup in Compose.
- Discovery lag: a started service sees its neighbours only after the registry caches refresh. The defaults
  (about a minute in total) are shortened to 5 s: client registry fetch, LoadBalancer cache, Eureka server response
  cache. The cost is more registry traffic, which does not matter for a handful of containers.
