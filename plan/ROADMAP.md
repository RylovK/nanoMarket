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

- `docker-compose.yml` (новые профили и сервисы), `ConfigServer/src/main/resources/config/` (конфиги новых сервисов).
- `OrderService/src/main/java/my/project/orderservice/service/impl/ProductReservationServiceImpl.java`, `OrderServiceImpl.java`, `controller/OrderController.java`: сага.
- `ProductService/.../service/impl/ProductServiceImpl.java` (резерв → событийный), `repository/specifications/ProductSpecification.java` (поиск).
- `CartService/.../service/impl/CartServiceImpl.java`, `entity/Cart.java`: очистка по событию, UUID пользователя.
- `*/src/main/resources/db/changelog/db.changelog-master.yaml`: outbox, `processed_events`, `@Version`, UUID.
- `SearchService/`: embeddings и гибридный поиск. `AssistantService/` (+ `src/main/resources/knowledge/`), `ConfigServer/src/main/resources/config/assistant-service.yml`: AI-ассистент.
- Новые модули: `events-contracts/`, `SearchService/`, `AnalyticsService/`, `ActivityService/`, `NotificationService/`, `AssistantService/`, а также `deploy/helm/`, `deploy/k8s/`, `observability/`. Документация: `docs/adr/`, `docs/architecture.md`.

## Проверка (сквозная, после каждого этапа)

1. `./mvnw verify`: unit-тесты и Testcontainers-интеграционные тесты зелёные.
2. `docker compose --profile infra --profile apps --profile observability up -d`, все контейнеры healthy.
3. E2E-сценарий (`scripts/e2e.sh` расширяется по мере этапов, нагрузка через k6):
   - логин в Keycloak;
   - ADMIN создаёт товар, товар находится через search;
   - CUSTOMER спрашивает ассистента, тот находит товар по описанию и добавляет его в корзину;
   - CUSTOMER оформляет заказ;
   - заказ становится CONFIRMED, корзина пуста, письмо пришло в Mailpit, продажа есть в ClickHouse, просмотр и заказ видны в ленте активности.
4. В Grafana: один трейс через gateway → order → Kafka → product, логи находятся по traceId, consumer lag ≈ 0, AI-дашборд показывает токены и latency.
5. На Этапе 8 тот же сценарий проходит в k3d.

## Как это подать в резюме

На каждое решение пишется ADR, схема в `docs/architecture.md` обновляется, README остаётся кратким. В резюме формулируем решённые задачи, а не перечень технологий. Например:
- «устранил overselling и dual-write через сагу + transactional outbox (Debezium)»;
- «полнотекстовый поиск с морфологией и фасетами на Elasticsearch, CQRS read model из Kafka»;
- «аналитика на ClickHouse с ингестом из Kafka»;
- «лента активности и недавно просмотренные товары на Cassandra/ScyllaDB из того же потока Kafka: query-first модель, TTL + TWCS, RF=3 / LOCAL_QUORUM»;
- «сквозная трассировка на OpenTelemetry»;
- «AI-ассистент на Spring AI: tool calling к микросервисам от имени пользователя (JWT), память диалога в Cassandra, RAG по базе знаний, гибридный поиск BM25 + векторы (RRF) с замером качества, метрики токенов в Grafana»;
- «деплой в Kubernetes через Helm и операторы».

**Порядок работы:** Этапы 0 и 1 закрыты, дальше Этап 2 (Kafka и сага). Шаги идут ветками и PR (связанные шаги можно объединять в один PR), коммиты только по команде.
