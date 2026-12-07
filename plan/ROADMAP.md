# nanoMarket: план модернизации и изучения технологий

## Context

nanoMarket — учебный интернет-магазин на Spring Cloud (Java 17, Boot 3.4.0, Spring Cloud 2024.0, Maven multi-module):
ConfigServer, EurekaServer, GatewayServer, ProductService (Postgres + MinIO), CartService (Redis), OrderService (Postgres).
Цель: поднять скилл и усилить резюме. Нужно освежить проект и поэтапно внедрить Kafka, колоночную БД, wide-column БД, полнотекстовый поиск,
observability (логи, метрики, трейсы), Keycloak, Outbox + Debezium, Schema Registry + Avro, Spring AI и Kubernetes.
Каждая технология должна закрывать реальную задачу магазина, а не стоять для галочки.

Выбранный стек: **Java 25 + Spring Boot 4.x**, **OpenTelemetry + Grafana LGTM**, **Elasticsearch**, **ClickHouse**,
**Cassandra или ScyllaDB** (выбор отложен до Этапа 5, код одинаковый: CQL и тот же драйвер),
**Kafka (KRaft) + Schema Registry/Avro + Debezium**, **Keycloak**, **Spring AI 2.1 (Ollama локально, облачная LLM профилем)**,
**k8s (k3d/kind) + Helm**.

---

## Что нашёл в проекте (это вход для Этапа 0)

**Сборка и инфраструктура**
- Корневой `pom.xml` импортирует Boot BOM вместо `<parent>`. Spring Cloud BOM продублирован в каждом модуле, версии lombok, mapstruct, liquibase и springdoc захардкожены по модулям. `liquibase-maven-plugin` подключён как dependency, есть лишние milestone-репозитории.
- В корневом pom стоит `spring-boot-starter-web` для **всех** модулей, включая реактивный GatewayServer: MVC конфликтует с Spring Cloud Gateway.
- `com.spotify:dockerfile-maven-plugin` архивирован и пушит образ на `install`. В каждом модуле лежит свой `mvnw`.
- Dockerfile: `openjdk:17.0.1-jdk-slim` (образ deprecated), внутри полный JDK, процесс от root, jar собирается вне Docker.
- `docker-compose.yml`: у MinIO том `./minio_data:/data`, а сервер запущен с `/minio-image/storage`, поэтому данные не сохраняются. `REDIS_PASSWORD` не применяется. Product и Order делят одну БД `nanomarket_db` (shared database anti-pattern).
- Конфиги живут во внешнем git-репо `nanomarket-config-repo`, а частичные копии в `ConfigServer/src/main/resources/config/*.yml` расходятся с ним (там `localhost`). Секреты лежат в открытом виде.
- Тестов фактически нет: только `contextLoads`.

**Баги в бизнес-логике**
- `OrderService/.../service/impl/ProductReservationServiceImpl.java`:
  - `@Bulkhead`, `@CircuitBreaker` и `@Retry` висят на **private** методах `reserveProducts` и `getProductAvailability`. Spring AOP через прокси их не видит, аннотации не срабатывают.
  - `fallbackCheckStockAndReserveProducts` возвращает пустой `OrderEntity`, `OrderController.createOrder` его сохраняет. В итоге клиент получает 200 и пустой заказ с total=0.
  - `@Retry` на всём `checkStockAndReserveProducts` неидемпотентен: повтор после успешного reserve зарезервирует товар второй раз. Компенсации тоже нет: если упадут `clearCart` или `save`, остатки уже списаны, а заказа нет. Это решается сагой на Этапе 2.
- `ProductService/.../service/impl/ProductServiceImpl.reserveProducts`: read-modify-write без блокировок, при параллельных заказах возможен overselling.
- `ProductController.getProducts`: `sort` парсится вручную через `split(",")`. Значение без запятой даёт 500, имя поля не валидируется.
- `Product.equals/hashCode` берут `getId()`, у нового объекта это NPE.
- Аутентификации нет: `customerId` и `cartId` приходят от клиента, `CartController` отдаёт entity.
- В `OrderServiceImpl.updateOrderStatus` стоит `//TODO: add logic for statuses processing(message sending?)`. Это естественная точка входа для Kafka.
- `ProductSpecification` ищет через `LIKE %name%`. Это естественная точка входа для Elasticsearch.

---

## Целевая архитектура

```
                 Keycloak (OIDC)
                      │ JWT
Client ──► Gateway (SCG, OAuth2 RS, Redis rate-limit) ──► product / cart / order / search / analytics / activity / assistant
                                                            │
  product-service ─(outbox→Debezium)─► product.events ───► search-service ──► Elasticsearch (BM25 + dense_vector)
  assistant-service ─(ChatClient + tools, JWT пользователя)─► search / product / cart / order
         ├──► Ollama: chat + embeddings (облачная LLM профилем)
         └──► Cassandra/ScyllaDB (память диалога, keyspace assistant)
  order-service  ─(outbox→Debezium)─► order.events ──┬──► product-service (резерв/компенсация) ─► inventory.events ─► order-service
                                                     ├──► cart-service (очистка корзины)
                                                     ├──► notification-service (Mailpit)
                                                     └──► ClickHouse (Kafka Engine + MV) ◄── analytics-service (отчёты)
  ProductViewed / CartItemAdded / order.events ─┬──► ClickHouse: агрегаты по всем пользователям (OLAP)
                                                └──► activity-service ──► Cassandra/ScyllaDB: данные одного пользователя (TTL)
  Все сервисы ─OTLP─► OTel Collector ─► Tempo (трейсы) / Prometheus (метрики) / Loki (логи) ─► Grafana
  Kafka (KRaft) + Schema Registry (Avro) + Kafka Connect (Debezium)
```

Новые сервисы: **search-service**, **analytics-service**, **activity-service**, **notification-service**, **assistant-service**, плюс модуль **events-contracts** (Avro-схемы).
Eureka и ConfigServer остаются для docker-compose. В k8s их отключаем профилем: там используются Service DNS и ConfigMaps.

---

## Этап 0. Подготовка и модернизация (≈2–3 недели)

Каждый шаг делаем отдельной веткой и отдельным PR, после каждого шага проект собирается и проходит тесты.

**0.1 Чистка сборки.** Корневой `pom.xml`:
- `spring-boot-starter-parent` ставим как `<parent>`, Spring Cloud BOM подключаем один раз в root `dependencyManagement`, версии библиотек выносим в `<properties>`.
- Убираем `starter-web` из root, spotify-плагин, milestone-репо, `liquibase-maven-plugin` из dependencies. Оставляем один `mvnw` в корне.
- Добавляем `maven-enforcer-plugin` (версия Java, dependency convergence).

**0.2 Java 25.** ✅ `java.version=25`, Lombok 1.18.48, Maven Wrapper 3.9.15, образы на `eclipse-temurin:25-jre`.
- Boot 3.4 Java 25 не поддерживает (Byte Buddy/ASM), поэтому сюда же вошёл переход на **Boot 3.5.16 + Spring Cloud 2025.0.3**.
- Заодно сделана часть 0.6: внешний config-репо заменён локальным (см. 0.6).

**0.3 Spring Boot 3.5 → 4.x.** ✅ **Boot 4.2.0 + Spring Cloud 2026.0.0** (Spring Framework 7.1, Hibernate 7.4, Jackson 3.1, Liquibase 5), springdoc 3.2.1, resilience4j 2.4.0.
- Черновик миграции сделан рецептом **OpenRewrite** (`UpgradeSpringBoot_4_0` + `UpgradeSpringCloud_2025_1`, запуск без правки pom: `./mvnw org.openrewrite.maven:rewrite-maven-plugin:run -Drewrite.recipeArtifactCoordinates=... -Drewrite.activeRecipes=...`). Рецепт переименовал стартеры (`starter-webmvc`, `starter-liquibase`, `spring-cloud-starter-gateway-server-webflux`), но надобавлял мусора: BOM в каждом модуле, захардкоженные версии, удалённый `starter-aop` (в Boot 4 он стал `starter-aspectj`). Результат вычищен вручную, версии подняты до 4.2.
- **OpenFeign → HTTP Service Clients**: интерфейсы с `@HttpExchange` + `@ImportHttpServices` (`HttpClientsConfig` в Cart/Order). Имя группы = serviceId в Eureka: Spring Cloud LoadBalancer сам подставляет `http://<group>` и балансирует.
- `RedisConfig` в CartService удалён (он хардкодил хост и тянул Jackson 2 `GenericJackson2JsonRedisSerializer`). Теперь работает автоконфигурация из `spring.data.redis.*`, это закрывает пункт из 0.6.
- Override `lombok.version` и версия enforcer убраны: Boot 4.2 управляет ими сам.

**0.4 Современная Java и Spring.** ✅
- Virtual threads включены для всех сервисов (`spring.threads.virtual.enabled=true` в общем `config/application.yml`). На Java 24+ `synchronized` больше не пинит carrier-поток (JEP 491).
- DTO переведены на records: `BrandDTO`, `CategoryDTO`, `ProductDTO`, `OrderDTO`, `Cart` (в OrderService). MapStruct 1.6 маппит records через конструктор.
- Ошибки отдаются как `ProblemDetail` (RFC 9457, `application/problem+json`): в каждом сервисе один `GlobalExceptionHandler extends ResponseEntityExceptionHandler`, ошибки валидации полей лежат в свойстве `errors`.
- Свои исключения вместо `IllegalArgument/IllegalState`: not found → 404, нехватка товара → 409, пустая корзина → 422, сбой вызова другого сервиса → 502, остальное → 500 без утечки деталей.

**0.5 Минимальные фиксы багов.** ✅ (полноценное решение придёт с сагой)
- Резерв товара атомарный: `update Product set quantity = quantity - :q where id = :id and quantity >= :q` (`ProductRepository.decreaseStock`). Позиции блокируются в порядке id, чтобы не ловить deadlock. При нехватке возвращается 409, а уже списанные позиции откатываются вместе с транзакцией.
- Fallback'и удалены, поэтому пустой заказ больше не сохраняется: при сбое клиент получает ошибку, и заказ не создаётся.
- Resilience4j подключён через `resilience4j-spring-boot4` (версией управляет Spring Cloud BOM). Аннотации стоят на public-методах отдельных бинов `ProductGateway` / `CartGateway`. Retry повторяет запрос только при 5xx и сетевых ошибках. Circuit breaker не считает 4xx сбоями, а открытый breaker отдаёт 503. Резерв не ретраится, потому что он не идемпотентен.
- Thread-pool bulkhead убран: с virtual threads он не нужен.
- «Нет экземпляров в Eureka» (`IllegalStateException` от LoadBalancer) переводится в `ServiceUnavailableException` → 503, а не 500. После рестарта сервиса клиенты видят его примерно через минуту (кэши Eureka-клиента и LoadBalancer). Если понадобится быстрее, тюнить `eureka.client.registry-fetch-interval-seconds` и `spring.cloud.loadbalancer.cache.ttl`.
- Таймауты HTTP-клиентов: `spring.http.serviceclient.<group>.connect-timeout` / `read-timeout`.
- Из CartService и ProductService убран `spring-cloud-starter-circuitbreaker-resilience4j`. В ProductService он вообще не использовался, а в CartService неявно оборачивал клиентов.
- Параметр `sort` проверяется по whitelist (`@Pattern`: id, name, price, quantity + asc/desc), `page` и `size` проверяются на границы. На ошибку возвращается 400 со списком `errors`.
- `equals/hashCode` перенесены в `BaseEntity`: сравнение по id и классу, `Hibernate.getClassLazy` для прокси, константный hashCode. Раньше был NPE на новых entity, а hashCode менялся после persist.
- В `ProductReservationRequest` добавлен `@NotNull` для productId и quantity.
- **Generic CRUD в ProductService** (пакет `crud`):
  - `AbstractCrudController<C, U, R, F>` и `BaseEntityService<C, U, R, F>` / `AbstractEntityService` (template method с хуками `before*` для связей по id);
  - бизнес-валидация вынесена в отдельные `EntityValidator<C, U>`-бины (пакет `validator/`, покрыты unit-тестами), сервис вызывает их до маппинга;
  - 404 — единое `EntityNotFoundException(тип, id)`; класс сущности передаётся в конструктор `AbstractEntityService`, в реализациях сервисов про not found ничего нет;
  - `CrudMapper` + `CrudMapperConfig`: MapStruct никогда не копирует id и timestamps из запроса, непокрытые поля валят сборку;
  - `BaseEntityRepository`.

  DTO разделены на `XxxRequest` / `XxxResponse` / `XxxFilter`, фильтр уходит в `Specification`. Нарушение уникальности даёт 409 (вместо Spring Validator'ов в контроллерах). `DataIntegrityViolationException` тоже даёт 409 (удаление используемого бренда). Сортировка проверяется по whitelist ресурса, пагинация через Spring Data `Pageable` (max size 100).

  Изменения API:
  - у товара `brandId`/`categoryId` вместо вложенных объектов;
  - `GET /categories` отдаёт постраничный плоский список, дерево на `/categories/tree`;
  - create → 201, delete → 204;
  - загрузка изображения — multipart-поле `file`.

**0.6 Конфигурация.** ✅
- ✅ (сделано в 0.2) Конфиги в монорепо: `ConfigServer/src/main/resources/config/`, native-профиль. Хосты задаются плейсхолдерами с docker-дефолтами (`${DB_HOST:postgres}` и т.д.).
- ✅ (сделано в 0.3) `RedisConfig` удалён, работает `spring.data.redis.*`.
- ✅ Секреты в `.env` (git-ignored, шаблон `.env.example`). Compose подставляет их через `${VAR:?...}` (без `.env` падает с понятной ошибкой) и передаёт сервисам как `DB_USER`/`DB_PASSWORD`, `REDIS_PASSWORD`, `MINIO_*`. В конфигах Config Server у секретов нет дефолтов: плейсхолдеры резолвит клиент из своего окружения.
- ✅ Redis с паролем: в образе нет env-переменной для пароля, включаем `redis-server --requirepass`; healthcheck авторизуется через `REDISCLI_AUTH`.
- Внешний репо `nanomarket-config-repo` соответствует ветке `origin/dev` (Kafka, saga-service), а не master. Перед Этапом 2 разобрать, что из `dev` переиспользовать.
- ✅ Gateway-маршруты описаны явно (`gateway-server.yml`), discovery locator выключен. Публичный API: `/api/v1/{products,brands,categories,carts,orders}/**` → `lb://<service>`. Внутренний `/api/v1/stocks/**` наружу не публикуется (Cart/Order ходят в product-service напрямую через Eureka). OpenAPI каждого сервиса: `/v3/api-docs/<service-id>`. Старые пути `/<service-id>/api/...` больше не работают.

**0.7 Database per service.** ✅ Отдельные `product_db` и `order_db`, у каждой свой владелец (`product_service` / `order_service`). Liquibase остаётся в каждом сервисе.
- Init-скрипт `docker/postgres/initdb/01-create-service-databases.sh` (монтируется в `/docker-entrypoint-initdb.d`) создаёт роль и базу на сервис и отбирает `CONNECT` у `PUBLIC`: сервис не может подключиться к чужой базе. Значения передаются через psql-переменные (`:"ident"`, `:'literal'`), без склейки SQL в shell.
- Суперпользователь Postgres нужен только init-скрипту, сервисы ходят под своими ролями. Учётки лежат в `.env` (`PRODUCT_DB_*`, `ORDER_DB_*`).
- Данные переехали в именованный volume `postgres_data`: init-скрипты выполняются только на пустом каталоге данных, а старый `./nanomarket_db_data` (общая `nanomarket_db` под root) больше не используется.
- Healthcheck `pg_isready -h localhost`: во время init временный сервер слушает только unix-сокет, поэтому сервисы не стартуют, пока базы не созданы.

**0.8 Контейнеры.** ✅
- Один multi-stage `Dockerfile` в корне на все модули (`--build-arg MODULE=ProductService`), отдельные Dockerfile в модулях удалены:
  - jar собирается внутри Docker (`eclipse-temurin:25-jdk`, кэш `~/.m2` через `RUN --mount=type=cache`), поэтому `./mvnw package` перед `docker compose up --build` больше не нужен;
  - стадия сборки не зависит от `MODULE`, и BuildKit собирает reactor один раз на все шесть образов;
  - jar раскладывается на слои (`java -Djarmode=tools ... extract --layers`): зависимости (~97 MB) кэшируются отдельно от кода приложения (~90 KB);
  - runtime на `eclipse-temurin:25-jre`, пользователь `spring` (non-root), `curl` только для healthcheck.
  - Выбран Dockerfile, а не buildpacks: всё видно в одном файле, не нужен тяжёлый Paketo builder.
- AOT cache JDK 25 отложен: training run (`-XX:AOTCacheOutput` + `spring.context.exit=onRefresh`) поднимает контекст, а сервисам для этого нужны Config Server и БД. Раскладка `application.jar` + `lib/` уже подходит для него, вернёмся на Этапе 8.
- Compose:
  - профили `infra` (Postgres, Redis, MinIO) и `apps` (Spring-сервисы), `observability` появится на Этапе 1. `COMPOSE_PROFILES=infra,apps` в `.env`, поэтому обычный `docker compose up` поднимает всё;
  - healthchecks Spring-сервисов на `/actuator/health/readiness` (`management.endpoint.health.probes.enabled`), `depends_on: service_healthy`, общие настройки через YAML-якоря (`x-spring-service`, `x-readiness`). `docker compose up --wait` дожидается готовности всего стека;
  - MinIO: официальные образы `minio/minio` больше не публикуются, перешли на `cgr.dev/chainguard/minio` (тот же сервер, собранный из исходников). Починены каталог данных (`server /data` вместо пути вне volume) и healthcheck (`mc ready`); загрузка картинок товара работает;
  - Redis и MinIO хранят данные в именованных volumes вместо bind-каталогов `./redis_data` / `./minio_data`;
  - убраны `container_name` (имена даёт Compose: `nanomarket-postgres-1`), `tty`/`stdin_open` у Postgres.
- На потом: ссылка на картинку `http://minio:9000/...` — внутренний адрес, а бакет закрыт. Нужны presigned URL или публичный доступ на чтение через Gateway.

**0.9 Тесты.** ✅ `./mvnw verify`: unit-тесты (`*Test`, surefire) и интеграционные (`*IT`, failsafe) на Testcontainers/WireMock, всего 58 тестов, около 1,5 минуты.
- Интеграционные тесты идут без Config Server и Eureka. Тестовый `src/test/resources/application.yml` заменяет основной (test-classes стоят в classpath первыми) и импортирует конфиги из исходников Config Server: pom копирует `ConfigServer/src/main/resources/config` в test classpath. Так тесты работают на тех же настройках, что и прод (Resilience4j, таймауты, пагинация). Вариант `spring.cloud.config.enabled=false` не работает: импорт `configserver:` из основного файла всё равно разбирается и падает.
- Testcontainers 2 + `@ServiceConnection`: Postgres (`postgres:17`, схему создаёт Liquibase, как в проде) и Redis. Контейнер — бин `@TestConfiguration`, живёт вместе с кэшированным Spring-контекстом.
- WireMock (`wiremock-standalone` 3.x) подменяет соседние сервисы. Вызовы идут через настоящий стек: HTTP Service Client → LoadBalancer (simple discovery client вместо Eureka) → Resilience4j. Перед каждым тестом circuit breakers сбрасываются.
- API-тесты через `MockMvcTester` (AssertJ, Spring Framework 7).
- ProductService:
  - `StockReservationIT`: 50 параллельных покупателей на 10 единиц → ровно 10 резервов, остаток 0 (без overselling); откат всего заказа, если не хватило одного товара; встречные заказы (a, b) и (b, a) без дедлока. Проверено: без сортировки по id Postgres отвечает `deadlock detected`;
  - `ProductApiIT`: 201/404/409/400, ProblemDetail, ограничение `size` до 100, 409 при удалении используемого бренда;
  - `ProductServiceImplTest`: порядок блокировок, not found или out of stock.
- OrderService, `CheckoutIT` (сценарий оформления заказа): заказ сохранён, резерв отправлен, корзина очищена; пустая корзина → 422; нехватка остатка → 409; резерв отклонён (409 от product-service) → заказа нет, корзина цела; 5xx на availability → 3 попытки и 502; резерв не ретраится.
- CartService, `CartApiIT` и `CartServiceImplTest`.
- Покрытие: JaCoCo пишет unit и IT в один `target/jacoco.exec`, отчёт `target/site/jacoco/index.html` (инструкции: product ≈59%, cart ≈81%, order ≈65%). Mockito подключается как `-javaagent` (на JDK 21+ динамическая загрузка агента выдаёт предупреждение, в будущих JDK будет запрещена).
- Найдено тестами и исправлено:
  - лишний слой ретраев: RestClient по умолчанию брал Apache HttpClient 5 (приходит с eureka-client), а он сам повторяет GET на 503 через 1 с. Вместе с `@Retry` получалось 6 запросов вместо 3. Cart и Order переведены на JDK HttpClient (`spring.http.clients.imperative.factory: jdk`);
  - в корзине `quantity` было `@Positive`, хотя 0 должен удалять товар (сервис это умеет, а API не пускал), а при `null` вылетал NPE и 500. Теперь `@NotNull @PositiveOrZero`.
- На потом: после рестарта сервис становится ready раньше, чем клиент Eureka подтянет реестр, и первые ~30 с вызовы соседей дают 503. На Этапе 8 Eureka уходит, но для compose можно уменьшить `registry-fetch-interval-seconds`.

**0.10 CI.** ✅ GitHub Actions (`.github/workflows/ci.yml`), бейдж в README.
- Job `build` на каждый PR и push в master: Temurin 25 с кэшем `~/.m2`, `./mvnw -B verify` (unit-тесты и Testcontainers на Docker раннера). Отчёты тестов (особенно полезны при падении) и JaCoCo прикладываются к запуску как артефакты, таблица покрытия выводится в summary запуска. `concurrency` отменяет устаревший прогон при новом push.
- Job `images` только после push в master и только если `build` зелёный. Матрица из 6 модулей, тот же корневой `Dockerfile`, `docker/build-push-action` с кэшем слоёв `type=gha`. Публикация в GHCR `ghcr.io/<owner>/nanomarket-<service>` с тегами `latest` и `sha-<commit>`, авторизация встроенным `GITHUB_TOKEN` (`packages: write` только у этого job). OCI-label `org.opencontainers.image.source` привязывает пакет к репозиторию.
- Dependabot (`.github/dependabot.yml`): раз в неделю PR с обновлениями Maven, базовых образов в `Dockerfile` и `docker-compose.yml`, GitHub Actions. Minor и patch группируются в один PR на экосистему, major приходят по одному. Выбран Dependabot, а не Renovate: встроен в GitHub, ничего не нужно ставить.
- Workflow проверен `actionlint`; первый настоящий прогон будет на PR.
- Вручную в GitHub: Settings → Branches, правило для `master` с обязательной проверкой «Build and test». Образы в GHCR по умолчанию приватные; для Этапа 8 сделать их публичными или дать кластеру токен на чтение.

**0.11 Документация.** README, диаграмма архитектуры (mermaid/C4), каталог `docs/adr/` для архитектурных решений (ADR).

**Готово, когда:** весь проект на Java 25 / Boot 4 собирается `./mvnw verify` с зелёными Testcontainers-тестами, `docker compose --profile infra --profile apps up` поднимает рабочий магазин, а e2e-скрипт проходит путь «товар → корзина → заказ».

---

## Этап 1. Observability: OpenTelemetry + Grafana LGTM (≈1–2 недели)

Делаем раньше Kafka: на следующих этапах всё асинхронное сразу будет видно в трейсах.
- `spring-boot-starter-opentelemetry` (Boot 4) во всех сервисах, экспорт по OTLP в **OTel Collector**. Collector раздаёт данные в **Tempo**, **Prometheus** и **Loki**, всё смотрим в **Grafana**. Для старта хватит образа `grafana/otel-lgtm`, на этапе k8s разносим компоненты по отдельности.
- Структурированные JSON-логи (`logging.structured.format.console=ecs`), traceId и spanId попадают в каждую строку.
- Контекст трейса прокидываем через Gateway, HTTP-клиенты и (позже) Kafka.
- Метрики:
  - стандартные RED и JVM;
  - бизнесовые: `orders_created_total`, `stock_reservation_failed_total`, таймер длительности саги;
  - exemplars, чтобы переходить из метрики в трейс.
- Дашборды и алерты в Grafana (provisioning из git), переход из лога в трейс.
- **k6** load-test-скрипт для генерации трафика и проверки дашбордов под нагрузкой.

**Готово, когда:** запрос `POST /orders` виден в Tempo одним трейсом gateway → order → cart/product, а логи этого запроса находятся в Loki по traceId.

---

## Этап 2. Kafka и событийная архитектура, сага (≈2–3 недели)

- Kafka в режиме **KRaft** в compose, UI берём Kafka UI или Redpanda Console.
- Топики (ключ определяет порядок сообщений):
  - `order.events` (ключ orderId): OrderCreated, OrderConfirmed, OrderCancelled;
  - `inventory.events` (ключ orderId): StockReserved, StockReservationFailed, StockReleased;
  - `product.events` (ключ productId, compacted): ProductUpsert, ProductDeleted.
- **Хореографическая сага** вместо синхронной цепочки в `ProductReservationServiceImpl`:
  1. `POST /orders` создаёт заказ `PENDING` и отвечает `202` с orderId.
  2. Product-service резервирует весь заказ одной транзакцией и публикует StockReserved или Failed.
  3. Order-service переводит заказ в `CONFIRMED` или `CANCELLED`.
  4. На OrderConfirmed cart-service чистит корзину.
  5. Отмена заказа освобождает остатки (компенсация).
- **notification-service** (новый): подписан на order.events и отправляет письма в **Mailpit**.
- Надёжность:
  - идемпотентные консьюмеры (таблица `processed_events`);
  - `DefaultErrorHandler` + DLT, `@RetryableTopic`;
  - на продюсере `acks=all` и идемпотентность;
  - понимание consumer group, rebalancing и партиций.
- Наблюдаемость Kafka: observation на KafkaTemplate и listener (трейс проходит через Kafka), метрика consumer lag.
- Тесты: Testcontainers Kafka, Awaitility.

**Готово, когда:** заказ проходит сагу асинхронно, падение product-service не теряет заказ (после рестарта он доезжает), а при параллельных заказах на последний товар ровно один получает CONFIRMED.

---

## Этап 3. Transactional Outbox + Debezium, Schema Registry + Avro (≈2 недели)

- Проблема dual-write: сохранить в БД и отправить в Kafka нельзя атомарно.
- Решение в два шага. Сначала сам пишешь outbox-таблицу и poller (`@Scheduled`), чтобы понять механику. Потом заменяешь poller на **Debezium** (Kafka Connect, Postgres `wal_level=logical`, Outbox Event Router SMT).
- Модуль **events-contracts**: Avro-схемы (`.avsc`), классы генерирует `avro-maven-plugin`.
- **Schema Registry** (Confluent или Apicurio), режим совместимости BACKWARD. Отдельно отрабатываем эволюцию схемы: добавляем поле с default и проверяем, что старый консьюмер продолжает работать.
- Нюанс Outbox + Avro: payload хранится в outbox как bytea, уже сериализованный Avro-сериализатором. Debezium передаёт его через binary converter. Финальный вариант выбираем при реализации и фиксируем в ADR.

**Готово, когда:** в коде сервисов нет прямых `kafkaTemplate.send` для доменных событий, все события идут через outbox → Debezium, а схемы лежат в Registry.

---

## Этап 4. Полнотекстовый поиск: Elasticsearch (≈2 недели)

- **search-service** (новый) на Spring Data Elasticsearch. Индекс `products` заполняется из `product.events`: это CQRS read model.
- Маппинг:
  - анализатор `russian` (морфология) и стоп-слова;
  - `edge_ngram` для автодополнения;
  - `keyword`-поля brand и category для фасетов, `price` для range-фильтра.
- API:
  - поиск с fuzziness, подсветкой (highlight) и фасетами (aggregations), сортировкой по релевантности и цене;
  - `/suggest` для автодополнения.
- Переиндексация без простоя: новый индекс плюс переключение alias. Полная пересборка индекса из product-service.
- Векторные поля и гибридный поиск добавляются в этот же индекс на Этапе 7.
- Gateway маршрутизирует `/api/v1/search/**`. LIKE-поиск в `ProductSpecification` остаётся простым фильтром либо удаляется.
- Тесты: Testcontainers Elasticsearch.

**Готово, когда:** «смартфоны самсунг» находит «Смартфон Samsung …», опечатка «samsng» тоже находит, фасеты считаются, а изменение товара доезжает в поиск через Kafka за секунды.

---

## Этап 5. ClickHouse (аналитика) и Cassandra/ScyllaDB (активность пользователя) (≈2–3 недели)

Один поток событий уходит в два хранилища с разными задачами: ClickHouse считает агрегаты по всем пользователям (OLAP),
Cassandra/ScyllaDB быстро отдаёт данные конкретного пользователя (OLTP, wide-column).

**5.1 ClickHouse: аналитика.**
- ClickHouse в compose.
- Ингест прямо из Kafka без кода: **Kafka Engine table** (`AvroConfluent` + Schema Registry), затем **Materialized View**, затем `MergeTree`, партиционирование по месяцу.
- Агрегаты через `SummingMergeTree` / `AggregatingMergeTree` MV: выручка по дням, топ товаров, средний чек, воронка (просмотр → корзина → заказ). Для воронки добавляем события `ProductViewed` и `CartItemAdded`.
- **analytics-service** (новый): REST-отчёты через `JdbcClient` + clickhouse-jdbc. Бизнес-дашборд в Grafana через ClickHouse datasource.
- Эксперимент для понимания колоночного хранения: сгенерировать ~10M событий и сравнить одни и те же агрегаты в Postgres и ClickHouse (время и объём на диске).

**5.2 Cassandra/ScyllaDB: activity-service (новый).**
- Задача: «недавно просмотренные товары» и лента действий пользователя («смотрел, положил в корзину, заказал»).
  Почему не Postgres: просмотров на порядки больше, чем заказов; читаются только «по пользователю, последние N»; старые записи удаляет TTL без cron и `DELETE`.
- Выбор Cassandra 5 или ScyllaDB делаем на старте шага (лицензия Apache 2.0 и узнаваемость против меньшего потребления памяти; ScyllaDB с 2025 года source-available). В резюме пишем «Cassandra/ScyllaDB (CQL)».
- Консьюмер Kafka читает те же события, что и ClickHouse: `ProductViewed`, `CartItemAdded`, `order.events`. Пользователь до Этапа 6 берётся из `customerId`, после него из `sub` JWT.
- Моделирование от запросов (query-first), денормализация, своя таблица под каждый запрос:
  - `recently_viewed`: partition key `user_id`, clustering `viewed_at DESC`, TTL 30 дней, повторный просмотр того же товара не плодит дубли;
  - `user_activity`: partition key `(user_id, month)` (bucketing против неограниченно растущих партиций), clustering `occurred_at DESC`.
- `TimeWindowCompactionStrategy` для таблиц с TTL; prepared statements; запись — это upsert, поэтому повторная доставка из Kafka идемпотентна без отдельной dedup-таблицы.
- Spring Data Cassandra (`CassandraTemplate` / репозитории), схема создаётся CQL-миграциями (не `schema-action: create`).
- REST: `/api/v1/activity/recently-viewed`, `/api/v1/activity/feed` через Gateway.
- Эксперимент с кластером: временно 3 узла в compose, RF=3, `LOCAL_QUORUM`; гасим один узел — чтение и запись продолжают работать, при двух упавших — нет. Результат описан в `docs/`.
- Тесты: Testcontainers (`CassandraContainer` + `@ServiceConnection`). Метрики драйвера в Grafana.

**Готово, когда:**
- после k6-прогона бизнес-дашборд в Grafana показывает выручку и топ товаров из ClickHouse, а эксперимент с цифрами описан в `docs/`;
- `GET /api/v1/activity/recently-viewed` отдаёт последние просмотры пользователя, записи старше TTL исчезают сами, а эксперимент с отказом узла описан в `docs/`.

---

## Этап 6. Безопасность: Keycloak / OAuth2 (≈1–2 недели)

- Keycloak в compose, realm `nanomarket` импортируется из json в репо. Роли CUSTOMER и ADMIN.
- Gateway работает как OAuth2 Resource Server (проверка JWT), сервисы тоже проверяют JWT (zero trust).
- Rate limiting по пользователю: Redis `RequestRateLimiter`.
- `customerId` и `cartId` берём из `sub` токена, а не из запроса. Миграция `customerId Long → UUID` в order и cart (Liquibase).
- CRUD товаров, брендов и категорий доступен только ADMIN.
- Межсервисные вызовы идут через client credentials.
- Тесты: `spring-security-test` (mock JWT) и Testcontainers Keycloak для e2e.

**Готово, когда:** без токена 401, CUSTOMER не может создать товар (403), а заказ создаётся только на свою корзину.

---

## Этап 7. Spring AI: гибридный поиск и AI-ассистент (≈2–3 недели)

Идёт после Keycloak: к этому моменту есть Elasticsearch (для векторов), JWT пользователя (для tools от его имени) и OTel (для трейсов LLM).
Версия: **Spring AI 2.1.x**. Линия 2.0.x поддерживает только Boot 4.0/4.1, а 2.1 собирается под Boot 4.2. На старте этапа проверить, вышла ли GA (2.1.0-RC1 вышел 23.10.2026).

**7.1 Основа.**
- `spring-ai-bom` подключаем один раз в root `dependencyManagement`.
- **Ollama** в compose (профиль `ai`), модели скачивает init-контейнер:
  - chat-модель с поддержкой tool calling (например, `qwen3`);
  - embedding-модель с хорошим русским (`bge-m3`).
- Облачная модель подключается профилем `cloud-llm` (`spring-ai-starter-model-anthropic` или openai). Модель выбирается через `spring.ai.model.chat` / `spring.ai.model.embedding`, ключ лежит в `.env`.
- Observability:
  - Spring AI сам пишет Micrometer-observations (`gen_ai.client.operation`, `gen_ai.client.token.usage`), spans LLM и tool calls видны в Tempo;
  - дашборд «AI» в Grafana: токены, latency, ошибки, вызовы tools;
  - логирование промптов и ответов по умолчанию выключено (PII).

**7.2 Гибридный поиск в search-service.**
- Embedding считается при обработке `product.events`:
  - текст = имя + бренд + категория + описание, его прогоняем через `EmbeddingModel`;
  - вектор пишется в поле `dense_vector` того же индекса `products`;
  - рядом хранится хэш текста, чтобы не пересчитывать embedding, если текст не изменился.
- `GET /api/v1/search?q=…&mode=keyword|semantic|hybrid`. Hybrid = BM25 + kNN, ранги сливаются через **RRF**.
  - Если лицензия позволяет, используем RRF-ретривер Elasticsearch, иначе считаем на стороне приложения по формуле `1/(k+rank)`. Это поучительно в любом случае.
- Смена embedding-модели = переиндексация через alias (механизм есть с Этапа 4).
- Оценка качества: golden set из ~30 запросов с релевантными товарами. Для keyword / semantic / hybrid меряем recall@10 и nDCG, цифры пишем в `docs/`.

**7.3 assistant-service (новый).**
- `ChatClient` с системным промптом: консультант магазина, отвечает только по теме магазина.
- Ответ стримится через SSE (`.stream().content()`). Маршрут Gateway `/api/v1/assistant/**`.
- Память диалога: `MessageWindowChatMemory` + `CassandraChatMemoryRepository` (Spring AI) в кластере из Этапа 5, отдельный keyspace `assistant`: partition key `conversationId`, сообщения отсортированы по времени, старые диалоги удаляет TTL. Подключается через `MessageChatMemoryAdvisor`. conversationId строится от `sub` из JWT.
- Структурированный ответ (`.entity(...)`): текст плюс список productId, чтобы UI рисовал карточки товаров.

**7.4 Tool calling.**
- `@Tool`-методы вызывают существующие сервисы через HTTP Service Clients (тот же паттерн, что `HttpClientsConfig` в Cart/Order):
  - `searchProducts` (hybrid из 7.2);
  - `getProductDetails` (цена, остаток);
  - `addToCart`;
  - `getMyOrders` / `getOrderStatus`.
- Безопасность:
  - JWT пользователя передаётся дальше (token relay);
  - `customerId` никогда не бывает параметром tool: он берётся из security context / `ToolContext` (защита от prompt injection);
  - оформление заказа ассистент не делает. Изменяющие действия требуют подтверждения пользователя (tool confirmation в Spring AI 2.1 или двухшаговый протокол).

**7.5 RAG по базе знаний.**
- Markdown-документы (доставка, оплата, возврат, гарантия) лежат в `AssistantService/src/main/resources/knowledge/`.
- ETL-пайплайн: `MarkdownDocumentReader` → `TokenTextSplitter` → `VectorStore` (`ElasticsearchVectorStore`, отдельный индекс `kb`).
- В чат подключается через `RetrievalAugmentationAdvisor` (или `QuestionAnswerAdvisor`), ответ ссылается на источник.

**7.6 Guardrails и тесты.**
- Отдельный, более строгий rate limit на `/api/v1/assistant/**` в Gateway (Redis `RequestRateLimiter` из Этапа 6), лимит `max-tokens`, `SafeGuardAdvisor`.
- Unit-тесты tools с замоканными клиентами, тесты `ChatClient` на заглушке `ChatModel`.
- Smoke-тест на Testcontainers Ollama.
- LLM-as-judge (`RelevancyEvaluator`, `FactCheckingEvaluator`) на golden-диалогах. Запускается отдельным Maven-профилем `-Pai-eval` и не входит в обычный `verify`: это медленно и недетерминированно.

**Готово, когда:**
- «что-нибудь тёплое для бега зимой» в режиме hybrid находит релевантные товары, которые keyword-поиск не находит;
- ассистент в одном диалоге находит товар, проверяет остаток, кладёт его в корзину текущего пользователя (по JWT) и отвечает «как вернуть товар» по базе знаний со ссылкой на источник;
- в Tempo виден один трейс gateway → assistant → LLM → tool → product-service, а токены видны на дашборде;
- всё работает офлайн на Ollama и переключается на облачную модель профилем.

---

## Этап 8. Kubernetes (≈3–4 недели)

- Локальный кластер **k3d** (или kind) на Docker Desktop.
- Профиль `k8s`: Eureka и Config client выключены, вместо них Service DNS и ConfigMaps/Secrets. Actuator-пробы liveness/readiness, graceful shutdown.
- **Helm**: один общий chart для Spring-сервисов, свой values-файл на сервис.
  - Deployment, Service, ConfigMap, Secret;
  - resources, HPA, PodDisruptionBudget;
  - securityContext (non-root).
- Инфраструктура через операторы и официальные charts:
  - **Strimzi**: Kafka KRaft и KafkaConnect с Debezium;
  - **CloudNativePG**: Postgres;
  - **ECK**: Elasticsearch;
  - **Altinity ClickHouse operator**;
  - **K8ssandra** или **Scylla Operator** (по выбору из Этапа 5);
  - Keycloak и Redis через официальные charts;
  - Schema Registry.
- assistant-service разворачивается тем же общим chart. Ollama в кластере опциональна (на CPU медленно), иначе включаем профиль `cloud-llm`.
- Observability в кластере: kube-prometheus-stack, Loki, Tempo, OpenTelemetry Operator.
- Входящий трафик через **Gateway API** (Envoy Gateway или Traefik). ingress-nginx выводится из поддержки, статус проверим на старте этапа.
- Dev loop через Skaffold или Tilt (опционально). CI собирает образы в GHCR и прогоняет `helm lint` / `helm template`.
- Тренировка эксплуатации: rolling update, kill pod (сага переживает), масштабирование консьюмеров и ребалансировка партиций.

**Готово, когда:** `helm install` поднимает весь магазин в k3d, e2e-сценарий проходит через Gateway API, а дашборды и трейсы работают внутри кластера.

---

## Ключевые файлы, которые затронем

- `pom.xml` (root) и `*/pom.xml`: сборка и версии.
- `*/Dockerfile`, `docker-compose.yml`, новые `.env.example` и `config-repo/`.
- `OrderService/src/main/java/my/project/orderservice/service/impl/ProductReservationServiceImpl.java`, `OrderServiceImpl.java`, `controller/OrderController.java`: сага.
- `OrderService/.../service/*FeignClient.java`, `CartService/.../service/ProductFeignClient.java`: переход на HTTP Service Clients.
- `ProductService/.../service/impl/ProductServiceImpl.java` (резерв), `controller/ProductController.java` (sort), `repository/specifications/ProductSpecification.java` (поиск).
- `CartService/.../service/impl/CartServiceImpl.java`, `entity/Cart.java`: очистка по событию, UUID пользователя.
- `*/src/main/resources/db/changelog/db.changelog-master.yaml`: outbox, `processed_events`, `@Version`, UUID.
- `SearchService/`: embeddings и гибридный поиск. `AssistantService/` (+ `src/main/resources/knowledge/`), `ConfigServer/src/main/resources/config/assistant-service.yml`: AI-ассистент.
- Новые модули: `events-contracts/`, `SearchService/`, `AnalyticsService/`, `ActivityService/`, `NotificationService/`, `AssistantService/`, а также `deploy/helm/`, `deploy/k8s/`, `observability/`, `docs/adr/`.

## Проверка (сквозная, после каждого этапа)

1. `./mvnw verify`: unit-тесты и Testcontainers-интеграционные тесты зелёные.
2. `docker compose --profile infra --profile apps --profile observability up -d`, все контейнеры healthy.
3. E2E-сценарий (Connekt-скрипт или k6):
   - логин в Keycloak;
   - ADMIN создаёт товар, товар находится через search;
   - CUSTOMER спрашивает ассистента, тот находит товар по описанию и добавляет его в корзину;
   - CUSTOMER оформляет заказ;
   - заказ становится CONFIRMED, корзина пуста, письмо пришло в Mailpit, продажа есть в ClickHouse, просмотр и заказ видны в ленте активности.
4. В Grafana: один трейс через gateway → order → Kafka → product, логи находятся по traceId, consumer lag ≈ 0, AI-дашборд показывает токены и latency.
5. На Этапе 8 тот же сценарий проходит в k3d.

## Как это подать в резюме

На каждый этап пишется ADR и раздел в README с диаграммой. В резюме формулируем решённые задачи, а не перечень технологий. Например:
- «устранил overselling и dual-write через сагу + transactional outbox (Debezium)»;
- «полнотекстовый поиск с морфологией и фасетами на Elasticsearch, CQRS read model из Kafka»;
- «аналитика на ClickHouse с ингестом из Kafka»;
- «лента активности и недавно просмотренные товары на Cassandra/ScyllaDB из того же потока Kafka: query-first модель, TTL + TWCS, RF=3 / LOCAL_QUORUM»;
- «сквозная трассировка на OpenTelemetry»;
- «AI-ассистент на Spring AI: tool calling к микросервисам от имени пользователя (JWT), память диалога в Cassandra, RAG по базе знаний, гибридный поиск BM25 + векторы (RRF) с замером качества, метрики токенов в Grafana»;
- «деплой в Kubernetes через Helm и операторы».

**Порядок работы:** начинаем с Этапа 0, шаг 0.1. Каждый шаг идёт отдельной веткой и PR, коммиты делаю только по твоей команде.
