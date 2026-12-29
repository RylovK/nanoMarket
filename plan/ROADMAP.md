# nanoMarket: план модернизации и изучения технологий

## Context

nanoMarket — учебный интернет-магазин на Spring Cloud: ConfigServer, EurekaServer, GatewayServer, ProductService (Postgres + MinIO),
CartService (Redis), OrderService (Postgres). Исходно Java 17 / Boot 3.4 без тестов, с багами в оформлении заказа.
Цель: поднять скилл и усилить резюме. Нужно освежить проект и поэтапно внедрить Kafka, колоночную БД, wide-column БД, полнотекстовый поиск,
observability (логи, метрики, трейсы), Keycloak, Outbox + Debezium, Schema Registry + Avro, Spring AI и Kubernetes.
Каждая технология должна закрывать реальную задачу магазина, а не стоять для галочки.

Выбранный стек: **Java 25 + Spring Boot 4.x**, **OpenTelemetry + Grafana LGTM**, **Elasticsearch**, **ClickHouse**,
**Cassandra или ScyllaDB** (выбор отложен до Этапа 5, код одинаковый: CQL и тот же драйвер),
**Kafka (KRaft) + Schema Registry/Avro + Debezium**, **Keycloak**, **Spring AI 2.1 (Ollama локально, облачная LLM профилем)**,
**k8s (k3d/kind) + Helm**.

---

## Целевая архитектура

```
                 Keycloak (OIDC)
                      │ JWT
Client ──► Gateway (SCG, OAuth2 RS, Redis rate-limit, /images/** → MinIO)
              └──► catalog / inventory / order (+ /carts) / search / analytics / activity / assistant
                                                            │
  catalog-service   ─(outbox→Debezium)─► product.events ──┬─► search-service ──► Elasticsearch (витрина ленты + BM25 + dense_vector)
  inventory-service ─(outbox→Debezium)─► stock.events   ──┘
  assistant-service ─(ChatClient + tools, JWT пользователя)─► search / catalog / inventory / order
         ├──► Ollama: chat + embeddings (облачная LLM профилем)
         └──► Cassandra/ScyllaDB (память диалога, keyspace assistant)
  order-service ─(outbox→Debezium)─┬─► inventory.commands ──► inventory-service (резерв/компенсация) ─► inventory.events ─► order-service
                                   └─► order.events (факты) ──┬──► notification-service (Mailpit)
                                                              └──► ClickHouse (Kafka Engine + MV) ◄── analytics-service (отчёты)
  ProductViewed / CartItemAdded / order.events ─┬──► ClickHouse: агрегаты по всем пользователям (OLAP)
                                                └──► activity-service ──► Cassandra/ScyllaDB: данные одного пользователя (TTL)
  Все сервисы ─OTLP─► OTel Collector ─► Tempo (трейсы) / Prometheus (метрики) / Loki (логи) ─► Grafana
  Kafka (KRaft) + Schema Registry (Avro) + Kafka Connect (Debezium)
```

Доменные сервисы после рефакторинга Этапа 3: **catalog-service** (переименованный `ProductService` без склада: карточки товаров, фото в MinIO, Redis-кэш), **inventory-service** (склад и резервы под заказы), **order-service** (поглощает `CartService`: корзины и заказы в Postgres + Redis-кэш, `OrderStateMachine`), **notification-service**, **search-service** (единая CQRS-витрина ленты карточек и поиска), **analytics-service**, **activity-service**, **assistant-service**, плюс модуль **events-contracts** (Avro-схемы).
Eureka и ConfigServer остаются для docker-compose. В k8s их отключаем профилем: там используются Service DNS и ConfigMaps.

---

## Этап 0. Подготовка и модернизация ✅

Архитектурные решения этапа описаны в `docs/adr/` (0002–0007), устройство системы в `docs/architecture.md`.

- **0.1 Сборка.** ✅ `spring-boot-starter-parent`, один Spring Cloud BOM, версии в `<properties>`, enforcer, один `mvnw` в корне.
- **0.2 Java 25.** ✅ Заодно Boot 3.5 (Boot 3.4 не поддерживает Java 25).
- **0.3 Boot 4.2 + Spring Cloud 2026.0.** ✅ Черновик миграции сделан OpenRewrite и вычищен вручную. OpenFeign заменён на HTTP Service Clients.
- **0.4 Современная Java и Spring.** ✅ Virtual threads, DTO на records, ошибки в формате `ProblemDetail` с корректными HTTP-кодами.
- **0.5 Баги.** ✅ Атомарный резерв товара без overselling и дедлоков; Resilience4j на рабочих местах, без fallback'ов и без ретрая неидемпотентного резерва; валидация входа. Generic CRUD в ProductService.
- **0.6 Конфигурация.** ✅ Конфиги Config Server в монорепо (native), секреты в `.env`, явные маршруты Gateway (`/api/v1/**`).
- **0.7 Database per service.** ✅ `product_db` и `order_db` со своими ролями, создаются init-скриптом Postgres.
- **0.8 Контейнеры.** ✅ Один multi-stage Dockerfile со слоями и non-root, профили compose `infra`/`apps`, readiness-healthchecks, MinIO от Chainguard.
- **0.9 Тесты.** ✅ Unit + интеграционные на Testcontainers и WireMock (конкурентный резерв, ретраи, коды ошибок), JaCoCo. Образы для тестов берутся из `docker-compose.yml`.
- **0.10 CI.** ✅ GitHub Actions: сборка и тесты на каждый PR, параллельно e2e на поднятом compose (`scripts/e2e.sh`), публикация образов в GHCR из master, Dependabot.
- **0.11 Документация.** ✅ README, `docs/architecture.md` (mermaid), ADR, e2e-скрипт `scripts/e2e.sh`. Задержки обнаружения в Eureka и LoadBalancer сокращены до 5 с: после старта сервисы видят друг друга за секунды, а не за минуту.

**Отложено на потом:**
- Ссылки на картинки `http://minio:9000/...` внутренние, бакет закрыт: нужны presigned URL или чтение через Gateway.
- Ветка `origin/dev` (Kafka, saga-service) и внешний `nanomarket-config-repo`: перед Этапом 2 решить, что переиспользовать.
- AOT cache JDK 25: training run требует Config Server и БД, вернуться на Этапе 8.
- Точки входа следующих этапов: `OrderServiceImpl.updateOrderStatus` (TODO на отправку событий, Этап 2), `LIKE`-поиск в `ProductSpecification` (Этап 4).
- Вручную в GitHub: защита ветки `master` с обязательной проверкой «Build and test». Образы в GHCR приватные: для Этапа 8 сделать публичными или дать кластеру токен.

---

## Этап 1. Observability: OpenTelemetry + Grafana LGTM ✅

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

**Прогресс** (решения в ADR 0008):
- **1.1 Трейсы, логи, LGTM.** ✅ Модуль `Observability` подключён ко всем сервисам. Один OTLP-эндпоинт на трейсы, метрики и логи, `grafana/otel-lgtm` в профиле `observability`. Logback → OTel appender, JSON-логи (ECS), SQL-спаны (`datasource-micrometer`). Без шума: трейс начинается только с входящего запроса, `/actuator` и `/eureka` не наблюдаются. Критерий «готово» проверяет `scripts/e2e.sh` (с `GRAFANA_URL`) в CI.
- **1.2 Метрики и дашборды.** ✅ Бизнес-метрики `orders_created_total`, `order_checkout_duration_seconds` (по `outcome`), `stock_reservation_failed_total` (по `reason`); таймер длительности саги появится на Этапе 2. Бакеты гистограмм (p50/p95/p99) и OTLP exemplars: из метрики в трейс Tempo. Дашборд `nanoMarket Overview & Checkout` и 4 алерта (provisioning из `docker/grafana/`). Нагрузка: `docker compose run --rm k6` (профиль `loadtest`), включая гонку за последний товар. Метрики, exemplars, дашборд и алерты проверяет `scripts/e2e.sh` в CI.

---

## Этап 2. Kafka, гибридная событийная архитектура и сага ✅

Гибридный паттерн реального e-commerce: **оркестрация ядра заказа** (команды и ответы в `order-service`) + **хореография доменных событий** (бизнес-факты для вторичных сервисов, поиска и аналитики). Код из старой ветки `origin/dev` не переиспользуем.

- Инфраструктура: Apache Kafka в режиме **KRaft** в compose + **Redpanda Console** (`:8085`) для просмотра топиков, заголовков `traceparent` и consumer lag.
- Общий модуль **EventsContracts** (`events-contracts`): чистые Java `record`-контракты и имена топиков (на Этапе 3.5 переводится на Avro + Schema Registry).
- Топики саги (ключ `orderId` определяет строгий порядок сообщений внутри партиции):
  - `inventory.commands`: `ReserveStockCommand`, `ReleaseStockCommand` (команды оркестратора к складу);
  - `inventory.events`: `StockReservedEvent`, `StockReservationFailedEvent`, `StockReleasedEvent` (ответы склада оркестратору);
  - `order.events`: `OrderCreatedEvent`, `OrderConfirmedEvent`, `OrderCancelledEvent` (чистые доменные факты для хореографии).
- **Реализованное ядро саги (2.1 ✅):**
  1. `POST /api/v1/orders` сохраняет заказ в статусе `PENDING`, публикует `OrderCreatedEvent` и `ReserveStockCommand` и отвечает `202 Accepted`.
  2. Склад резервирует весь заказ одной транзакцией и отвечает `StockReservedEvent` или `StockReservationFailedEvent` в `inventory.events`.
  3. `order-service` переводит заказ в `CONFIRMED` или `CANCELLED`, фиксирует таймер `order_saga_duration_seconds`, публикует `OrderConfirmedEvent` / `OrderCancelledEvent` и автоматически компенсирует запоздалые резервы или отмену подтверждённого заказа (`ReleaseStockCommand` → `StockReleasedEvent`).
  4. Надёжность и наблюдаемость: `acks=all` + идемпотентный продюсер, дедупликация `processed_events`, `DefaultErrorHandler` + `ExponentialBackOff` + DLT (`<topic>.dlt`), сквозной OTel-трейс через заголовки Kafka, тесты на Testcontainers Kafka + Awaitility, обновлённые `scripts/e2e.sh` и `k6`.

> **Перенос в Этап 3:** `notification-service` (Mailpit), события витрины (`product.events`, `stock.events`) и панели consumer lag перенесены в **шаг 3.3**, чтобы строить их сразу поверх чистых DDD-границ `catalog-service`, `inventory-service` и `order-service`.

---

## Этап 3. Рефакторинг бизнес-доменов (DDD), Transactional Outbox + Debezium, Schema Registry + Avro (≈3–4 недели)

Перед внедрением CDC/Outbox и жёстких Avro-контрактов выравниваем границы микросервисов по реальным Bounded Context'ам e-commerce (убираем наносервис корзины на голом Redis и разделяем каталог карточек товаров со складом, чтобы покупки не вызывали ложных обновлений карточек в поиске и AI-индексе).

**3.1 Консолидация домена покупки в `OrderService` и чистая модель состояния.**
- Перенос первичного хранения корзин из volatile in-memory Redis (`@RedisHash`) в Postgres `order_db` (таблицы `cart`, `cart_item`, Liquibase): корзина в современном магазине — долгоживущая бизнес-сущность, которую нельзя терять при рестарте или eviction кэша. Redis остаётся как look-aside кэш горячей корзины (и для rate-limiting на Этапе 6).
- Упразднение отдельного наносервиса `CartService`: маршрут `/api/v1/carts/**` в Gateway переводится на `order-service` (внешний REST API не ломается, исчезает лишняя JVM и синхронный HTTP-хоп на чекауте). Очистка корзины при переходе заказа в `CONFIRMED` выполняется локально в `order-service` в одной транзакции БД.
- Отказ от rich-логики внутри JPA-сущности: `OrderEntity` остаётся чистой моделью данных, правила переходов выносятся в декларативный компонент `OrderStateMachine`, а лямбдовый `OrderTransitionService` заменяется на плоский и читаемый сервис шагов саги.

**3.2 Разделение Каталога (`CatalogService`) и Склада (`InventoryService`) + быстрые карточки с фото.**
- Выделение нового микросервиса **`InventoryService`** (`inventory-service`, своя БД `inventory_db` и роль в `docker/postgres/initdb`):
  - таблицы `inventory_stock` (доступный остаток) и `stock_reservation` (резервы с привязкой к `order_id`, что делает компенсацию естественно идемпотентной);
  - batch-эндпоинт `GET /api/v1/stocks?productIds=...` для пакетной проверки наличия;
  - перенос сюда слушателя саги `inventory.commands` → `inventory.events` и бизнес-метрики `stock_reservation_failed_total`.
- Переименование и очистка `ProductService` → **`CatalogService`** (`catalog-service`, БД `catalog_db`):
  - удаление складского поля `quantity` из сущности `Product` (каталог отвечает только за карточки товаров, бренды, категории, цены и медиа в MinIO);
  - быстрая отдача карточек для пролистывания ленты: лёгкий DTO `ProductCardResponse` (с главным превью `thumbnailUrl`), batch-эндпоинт `GET /api/v1/products/cards?ids=...` (убирает N+1 HTTP-запрос из `order-service` при чекауте) и Redis-кэш карточек;
  - закрытие долга по картинкам MinIO: публичное read-only проксирование `/images/**` через Gateway в MinIO, чтобы ссылки на фото в карточках реально открывались снаружи.
- Синхронное обновление Maven reactor, ConfigServer, Gateway, Docker Compose, матрицы образов в `.github/workflows/ci.yml`, `scripts/e2e.sh` и `scripts/k6-checkout.js`.

**3.3 События витрины (`product.events`, `stock.events`), `NotificationService` (Mailpit), дашборды Kafka и ADR.**
- Публикация compacted-топиков для будущей CQRS-витрины:
  - `product.events` (ключ `productId`, `cleanup.policy=compact`) из `catalog-service`: `ProductUpsertEvent` (карточка + `thumbnailUrl`), `ProductDeletedEvent`;
  - `stock.events` (ключ `productId`, `cleanup.policy=compact`) из `inventory-service`: `StockUpdatedEvent` (`availableQuantity`, `inStock`).
- **`notification-service`** (новый): хореографически подписан на `order.events` и отправляет письма о статусе заказа в **Mailpit**.
- Панели Kafka consumer lag и длительности саги (`order_saga_duration_seconds`) на дашборде и в алертах Grafana; проверка доставки писем через API Mailpit в `scripts/e2e.sh`; фиксация новой доменной архитектуры в ADR 0009.

**3.4 Transactional Outbox (`@Scheduled` poller → Debezium CDC).**
- Проблема dual-write: сохранить изменения в БД и отправить сообщение в Kafka нельзя атомарно.
- Решение в два шага в `order-service`, `inventory-service` и `catalog-service`: сначала таблица `outbox_events` и собственный `@Scheduled` poller (чтобы руками пройти механику блокировок и доставки), затем замена poller'а на **Debezium** (Kafka Connect, Postgres `wal_level=logical`, Outbox Event Router SMT).

**3.5 Schema Registry + Avro в `EventsContracts` и эволюция схем.**
- Перевод модуля **`events-contracts`** с JSON records на Avro-схемы (`.avsc`), генерация классов через `avro-maven-plugin`.
- **Schema Registry** (Confluent или Apicurio), режим совместимости `BACKWARD`. Отдельно отрабатываем эволюцию схемы: добавляем поле с `default` и проверяем в тесте, что старый консьюмер продолжает работать.
- Связка Outbox + Avro: payload хранится в outbox как `bytea`, сериализованный Avro-сериализатором, и передаётся Debezium через binary converter (фиксируем в ADR).

**Готово, когда:** домены разделены на `catalog-service`, `inventory-service`, `order-service` (с корзиной в Postgres) и `notification-service` (Mailpit); карточки с фото быстро отдаются через Gateway с кэшем; в коде сервисов нет прямых `kafkaTemplate.send` для команд саги и доменных событий — всё идёт атомарно через outbox → Debezium со схемами в Schema Registry.

---

## Этап 4. Быстрая витрина ленты и полнотекстовый поиск: Elasticsearch (≈2 недели)

- **search-service** (новый) на Spring Data Elasticsearch — единая **CQRS Read Model** как для полнотекстового поиска, так и для **мгновенного пролистывания ленты карточек товаров с фото** без походов в Postgres.
- Индекс `products` асинхронно собирается и обогащается из двух потоков Kafka: `product.events` (название, описание, бренд, категория, цена, `thumbnailUrl`) и `stock.events` (флаг `inStock` / доступность).
- Маппинг:
  - анализатор `russian` (морфология) и стоп-слова;
  - `edge_ngram` для автодополнения;
  - `keyword`-поля brand и category для фасетов, `price` для range-фильтра, `inStock` для фильтра наличия, `thumbnailUrl` для рендера карточки в ленте.
- API:
  - быстрая выдача ленты каталога и поиск с fuzziness, подсветкой (highlight), фасетами (aggregations), сортировкой по релевантности, новизне и цене;
  - `/suggest` для автодополнения.
- Переиндексация без простоя: новый индекс плюс переключение alias. Полная пересборка индекса из `catalog-service` + `inventory-service`.
- Векторные поля и гибридный поиск добавляются в этот же индекс на Этапе 7.
- Gateway маршрутизирует `/api/v1/search/**`. `LIKE`-поиск в `CatalogService` остаётся только для админки либо удаляется.
- Тесты: Testcontainers Elasticsearch.

**Готово, когда:** лента карточек с фото и флагом `inStock` отдаётся из Elasticsearch за миллисекунды, «смартфоны самсунг» находит «Смартфон Samsung …», опечатка «samsng» тоже находит, фасеты считаются, а изменение карточки или остатка доезжает в витрину через Kafka за секунды.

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
- `customerId` и `cartId` берём из `sub` токена, а не из запроса. Миграция `customerId Long → UUID` в `order_db` (таблицы заказов и корзин, Liquibase).
- CRUD карточек товаров, брендов и категорий (`catalog-service`) и управление складскими остатками (`inventory-service`) доступны только ADMIN.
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
- `@Tool`-методы вызывают существующие сервисы через HTTP Service Clients (тот же паттерн, что `HttpClientsConfig` в `OrderService`):
  - `searchProducts` (hybrid из 7.2, `search-service`);
  - `getProductDetails` (карточка из `catalog-service` + остаток из `inventory-service`);
  - `addToCart` (`order-service`);
  - `getMyOrders` / `getOrderStatus` (`order-service`).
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
- в Tempo виден один трейс gateway → assistant → LLM → tool → catalog-service / inventory-service / order-service, а токены видны на дашборде;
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

- `docker-compose.yml` (новые профили и сервисы), `ConfigServer/src/main/resources/config/` (конфиги сервисов), `GatewayServer/` (маршруты API и `/images/**` → MinIO).
- `OrderService/`: консолидация корзины (`cart`, `cart_item` в `order_db` + Redis-кэш, удаление модуля `CartService`), чистая `OrderEntity`, `OrderStateMachine`, оркестрация саги.
- `CatalogService/` (переименованный `ProductService`): карточки товаров без остатков, `ProductCardResponse` с `thumbnailUrl`, Redis-кэш, публикация `product.events`.
- `InventoryService/` (новый): остатки `inventory_stock`, резервы `stock_reservation` по `order_id`, консьюмер `inventory.commands`, публикация `inventory.events` и `stock.events`.
- `*/src/main/resources/db/changelog/db.changelog-master.yaml`: `cart`/`cart_item`, `inventory_stock`/`stock_reservation`, `outbox_events`, `processed_events`, `@Version`, UUID.
- `SearchService/`: CQRS-витрина ленты карточек и полнотекстового поиска, embeddings и гибридный поиск. `AssistantService/` (+ `src/main/resources/knowledge/`), `ConfigServer/src/main/resources/config/assistant-service.yml`: AI-ассистент.
- Модули: `EventsContracts/`, `CatalogService/`, `InventoryService/`, `NotificationService/`, `SearchService/`, `AnalyticsService/`, `ActivityService/`, `AssistantService/`, а также `deploy/helm/`, `deploy/k8s/`, `Observability/`. Документация: `docs/adr/`, `docs/architecture.md`.

## Проверка (сквозная, после каждого этапа)

1. `./mvnw verify`: unit-тесты и Testcontainers-интеграционные тесты зелёные.
2. `docker compose --profile infra --profile apps --profile observability up -d`, все контейнеры healthy.
3. E2E-сценарий (`scripts/e2e.sh` расширяется по мере этапов, нагрузка через k6):
   - логин в Keycloak;
   - ADMIN создаёт карточку товара с фото в `catalog-service` и пополняет остаток в `inventory-service`, карточка с фото и `inStock` находится в витрине `search-service`;
   - CUSTOMER спрашивает ассистента, тот находит товар по описанию и добавляет его в корзину (`order-service`);
   - CUSTOMER оформляет заказ;
   - заказ становится CONFIRMED, корзина пуста, письмо пришло в Mailpit, продажа есть в ClickHouse, просмотр и заказ видны в ленте активности.
4. В Grafana: один трейс через gateway → order → Kafka → inventory, логи находятся по traceId, consumer lag ≈ 0, AI-дашборд показывает токены и latency.
5. На Этапе 8 тот же сценарий проходит в k3d.

## Как это подать в резюме

На каждое решение пишется ADR, схема в `docs/architecture.md` обновляется, README остаётся кратким. В резюме формулируем решённые задачи, а не перечень технологий. Например:
- «провёл DDD-рефакторинг границ микросервисов: разделил каталог карточек (read-heavy, Redis-кэш + MinIO) и складские резервы (write-heavy OLTP), консолидировал корзину и заказы в Postgres с кэшированием»;
- «устранил overselling и dual-write через оркестрируемую Kafka-сагу с компенсациями + хореографию доменных событий + transactional outbox (Debezium) + Schema Registry (Avro)»;
- «построил быструю CQRS-витрину ленты карточек и полнотекстового поиска с морфологией и фасетами на Elasticsearch из потоков событий каталога и склада»;
- «аналитика на ClickHouse с ингестом из Kafka»;
- «лента активности и недавно просмотренные товары на Cassandra/ScyllaDB из того же потока Kafka: query-first модель, TTL + TWCS, RF=3 / LOCAL_QUORUM»;
- «сквозная трассировка на OpenTelemetry»;
- «AI-ассистент на Spring AI: tool calling к микросервисам от имени пользователя (JWT), память диалога в Cassandra, RAG по базе знаний, гибридный поиск BM25 + векторы (RRF) с замером качества, метрики токенов в Grafana»;
- «деплой в Kubernetes через Helm и операторы».

**Порядок работы:** Этапы 0, 1 и 2 закрыты, дальше расширенный Этап 3 (подшаги 3.1 → 3.2 → 3.3 → 3.4 → 3.5). Шаги идут ветками и PR (связанные шаги можно объединять в один PR), коммиты только по команде.
