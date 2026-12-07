# Nanomarket

[![CI](https://github.com/RylovK/nanoMarket/actions/workflows/ci.yml/badge.svg)](https://github.com/RylovK/nanoMarket/actions/workflows/ci.yml)

**Nanomarket** is my own educational project for an online store built using a microservices architecture.

## Project Overview

The system based on Spring Cloud framework and consists of the following services:
- **ConfigServer**: Centralized configuration service.
- **EurekaServer**: Service registry and discovery server.
- **GatewayServer**: API Gateway that routes requests to appropriate microservices, providing authentication, rate limiting, and request filtering.
- **ProductService**: Manages products, categories, brands, product images, and inventory updates during order placement.
- **CartService**: Handles user shopping carts, leveraging Redis for data storage.
- **OrderService**: Processes customer orders from the cart, verifies product availability, assigns order numbers, and clears the cart upon completion.

## Technologies

The project utilizes the following technologies and tools:
- **Languages and Frameworks**: Java 25, Spring Boot 4, Spring Data, Spring Cloud (HTTP Service Clients for inter-service calls).
- **Containerization**: Docker, Docker Compose.
- **Monitoring and Resilience**: Actuator, Resilience4j.
- **Data Storage**: PostgreSQL, Redis, MinIO.
- **Development Utilities**: AOP, Lombok, MapStruct, Liquibase, Swagger, OpenAPI 3.0.



## Setup Instructions

### Prerequisites

To run the project, you need **Docker** with Compose v2. The images are built inside Docker
(multi-stage `Dockerfile` at the root), so no local JDK is required. Java 25 is needed only to build or run
the services outside Docker.

1. Clone the repository:
    ```bash
    git clone https://github.com/RylovK/nanoMarket.git
    cd nanoMarket
    ```

2. Create the local secrets file and set your values (it is git-ignored):
    ```bash
    cp .env.example .env
    ```

3. Build the images and start the shop; `--wait` returns when every container is healthy:
    ```bash
    docker compose up --build -d --wait
    ```

Compose profiles (`COMPOSE_PROFILES` in `.env`, `infra,apps` by default):
- `infra`: Postgres, Redis, MinIO. To run the services from the IDE: `docker compose --profile infra up -d`;
- `apps`: Config Server, Eureka, the services and the gateway. It needs `infra`;
- `observability`: will appear in Stage 1.

The API is available through the gateway at `http://localhost:8072/api/v1/...`
(`products`, `brands`, `categories`, `carts`, `orders`); OpenAPI docs of a service are at
`http://localhost:8072/v3/api-docs/<service-id>`.

### Upgrading Postgres

A new major version of Postgres cannot read the data directory of the previous one. The image keeps each
cluster in `/var/lib/postgresql/<major>/docker` inside the `postgres_data` volume, so after a major upgrade
the server starts with a new empty cluster and the old one stays unused next to it. The local data is for
development only, so the simplest way is to recreate the volumes and fill the shop again via the API:
```bash
docker compose down -v
docker compose up --build -d --wait
```
To keep the data, dump it with the old version first (`docker compose exec postgres pg_dumpall -U <user> > dump.sql`)
and restore it into the new one (`psql -f`). Dependabot does not propose Postgres majors for this reason.

## Tests

```bash
./mvnw verify
```
Runs unit tests (`*Test`) and integration tests (`*IT`). The integration tests start Postgres and Redis
in Docker via Testcontainers (Docker must be running) and stub the neighbouring services with WireMock.
The container images are read from `docker-compose.yml`, so tests and the local environment run the same versions.
Coverage report: `<module>/target/site/jacoco/index.html`.

CI (GitHub Actions, `.github/workflows/ci.yml`) runs the same `./mvnw verify` on every pull request and push
to master. After a push to master it publishes the images to GHCR: `ghcr.io/rylovk/nanomarket-<service>`
with the tags `latest` and `sha-<commit>`. Dependabot opens weekly pull requests with dependency updates.

## Current State

The project is currently under development. The following services are fully implemented:
- **ConfigServer**: Centralized configuration management for all microservices using Spring Cloud Config (native profile, configs in `ConfigServer/src/main/resources/config`).
- **EurekaServer**: Service discovery and registration, allowing microservices to dynamically locate each other.
- **GatewayServer**: API Gateway built with Spring Cloud Gateway, utilizing Project Reactor for reactive request handling and Resilience4j for circuit breaking, rate limiting, and fault tolerance.
- **ProductService**: Handles products, categories, brands, and inventory updates.
- **CartService**: Manages user carts using Redis.
- **OrderService**: Processes orders, verifies product availability, and clears carts after order completion.

## Future Plans
Integrate **Keycloak with OAuth2** for user authentication and authorization.
Add centralized logging and tracing using **ELK stack**.
Transition to an event-driven architecture with **Kafka** or **RabbitMQ**.