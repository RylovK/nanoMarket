# syntax=docker/dockerfile:1
# One image recipe for every Spring Boot module. docker compose passes the module directory:
#   docker build --build-arg MODULE=ProductService -t nanomarket/productservice .
# The jar is built inside Docker, so a fresh clone needs neither a local JDK nor a prior `./mvnw package`.

# --- 0. CI only: fill the Maven cache mount ---------------------------------------------------------
# A CI runner starts with an empty cache mount and would download everything from Maven Central, which may
# answer 429 (rate limit). CI copies its restored ~/.m2/repository into the mount first, see ci.yml:
#   docker buildx build --target m2-seed --build-context m2=$HOME/.m2/repository .
# Other builds skip this stage: nothing depends on it.
FROM maven:3.10.2-eclipse-temurin-25 AS m2-seed
RUN --mount=type=cache,id=nanomarket-m2,target=/root/.m2 \
    --mount=type=bind,from=m2,target=/seed \
    mkdir -p /root/.m2/repository && cp -R /seed/. /root/.m2/repository/

# --- 1. Build the whole reactor ------------------------------------------------------------------
# This stage does not depend on MODULE: when compose builds all services, BuildKit runs it once
# and every service image reuses the result.
# Maven comes with the image instead of being downloaded by the wrapper;
# keep its version equal to .mvn/wrapper/maven-wrapper.properties
FROM maven:3.10.2-eclipse-temurin-25 AS build
WORKDIR /workspace
COPY . .
# The cache mount keeps the dependencies between builds (it is not part of the image)
RUN --mount=type=cache,id=nanomarket-m2,target=/root/.m2 \
    mvn -B -ntp package -DskipTests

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
