# 0006. One multi-stage Dockerfile for all modules

- **Status:** Accepted
- **Date:** 2026-12-07

## Context

Every module had its own Dockerfile on the deprecated `openjdk:17.0.1-jdk-slim` image with a full JDK, running as root.
The jar had to be built on the host with `./mvnw package` before `docker compose up --build`, and a forgotten build
shipped an old jar. An archived Maven plugin pushed images during `install`.

## Decision

One root `Dockerfile`, the module selected by `--build-arg MODULE=ProductService`:

1. **build** on `eclipse-temurin:25-jdk`: `./mvnw package` of the whole reactor with a BuildKit cache mount for
   `~/.m2`. The stage does not depend on `MODULE`, so BuildKit builds it once for all six images.
2. **extract**: `java -Djarmode=tools -jar application.jar extract --layers` splits the jar into dependencies,
   loader, snapshot dependencies and application layers.
3. **runtime** on `eclipse-temurin:25-jre`, the layers copied from the least to the most frequently changed,
   a non-root user `spring`, `curl` only for the healthcheck.

The same Dockerfile is used by Compose and by CI, which publishes the images to GHCR.

## Alternatives

- **Cloud Native Buildpacks (`spring-boot:build-image`):** no Dockerfile to maintain, but a heavy builder image and
  less visible: the point of the project is to see every step.
- **Jib:** builds without Docker, but needs the jar build outside the container again and a plugin per module.
- **A Dockerfile per module:** six copies of the same file.

## Consequences

- A fresh clone needs only Docker. A code change rebuilds only the small application layer (about 90 KB against
  about 97 MB of dependencies), which is also what gets pushed and pulled.
- The build context is the whole repository, so `.dockerignore` must keep `target/`, `.git/` and `.env` out.
- The JDK 25 AOT cache is postponed: its training run needs Config Server and the databases.
