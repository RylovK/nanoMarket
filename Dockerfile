# syntax=docker/dockerfile:1
# One image recipe for every Spring Boot module. docker compose passes the module directory:
#   docker build --build-arg MODULE=ProductService -t nanomarket/productservice .
# The jar is built inside Docker, so a fresh clone needs neither a local JDK nor a prior `./mvnw package`.

# --- 1. Build the whole reactor ------------------------------------------------------------------
# This stage does not depend on MODULE: when compose builds all services, BuildKit runs it once
# and every service image reuses the result.
FROM eclipse-temurin:25-jdk AS build
WORKDIR /workspace
COPY . .
# The cache mount keeps the Maven wrapper and the dependencies between builds (it is not part of the image)
RUN --mount=type=cache,target=/root/.m2 \
    sh ./mvnw -B -ntp package -DskipTests

# --- 2. Split the jar into layers ------------------------------------------------------------------
# Dependencies change rarely and the application code changes often: separate layers let Docker
# reuse the dependency layers on rebuild and push/pull only the application layer.
FROM eclipse-temurin:25-jre AS extract
ARG MODULE
WORKDIR /extract
COPY --from=build /workspace/${MODULE}/target/*.jar application.jar
RUN java -Djarmode=tools -jar application.jar extract --layers --destination extracted

# --- 3. Runtime image ----------------------------------------------------------------------------
FROM eclipse-temurin:25-jre
# curl is used only by the compose healthcheck (/actuator/health/readiness)
RUN apt-get update \
    && apt-get install -y --no-install-recommends curl \
    && rm -rf /var/lib/apt/lists/* \
    && groupadd --system spring \
    && useradd --system --gid spring --no-create-home spring
WORKDIR /application
# from the least to the most frequently changed layer
COPY --from=extract /extract/extracted/dependencies/ ./
COPY --from=extract /extract/extracted/spring-boot-loader/ ./
COPY --from=extract /extract/extracted/snapshot-dependencies/ ./
COPY --from=extract /extract/extracted/application/ ./
USER spring
ENTRYPOINT ["java", "-jar", "application.jar"]
