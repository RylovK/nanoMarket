# 0002. A database and a role per service

- **Status:** Accepted
- **Date:** 2026-12-07

## Context

The product and order services shared one Postgres database `nanomarket_db` under the superuser. Any service
could read and change another service's tables, so the schema of one service was a hidden contract of the other,
and the services could not be changed or scaled independently.

## Decision

- Each service owns its data: `product_db` with the role `product_service`, `order_db` with the role
  `order_service`; the cart service keeps carts in Redis. Other services get the data only through the API.
- One Postgres container hosts both databases in development. The init script
  `docker/postgres/initdb/01-create-service-databases.sh` creates a role and a database per service and revokes
  `CONNECT` from `PUBLIC`, so a service cannot connect to a foreign database. The superuser is used only by the
  script; the credentials are in `.env`.
- Each service keeps its own Liquibase migrations.

## Alternatives

- **One database with a schema per service:** weaker isolation, the services still share one connection pool
  and one backup.
- **A Postgres container per service:** the strongest isolation, but more memory on a laptop; one container with
  separate databases and roles gives the same ownership rules.

## Consequences

- No joins and no transactions across services. Checkout spans two databases, so its consistency has to be built
  in the application: synchronously for now ([ADR 0004](0004-synchronous-calls-with-resilience4j.md)), with a saga
  and an outbox in Stages 2–3.
- The init scripts run only on an empty data directory: adding a service database to an existing volume needs
  `docker compose down -v` or a manual `CREATE DATABASE`.
