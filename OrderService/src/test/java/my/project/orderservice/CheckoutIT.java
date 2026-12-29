package my.project.orderservice;

import com.github.tomakehurst.wiremock.junit5.WireMockExtension;
import com.jayway.jsonpath.JsonPath;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import my.project.events.OrderCancelledEvent;
import my.project.events.OrderConfirmedEvent;
import my.project.events.OrderCreatedEvent;
import my.project.events.ReleaseStockCommand;
import my.project.events.ReserveStockCommand;
import my.project.events.StockItem;
import my.project.events.StockReleasedEvent;
import my.project.events.StockReservationFailedEvent;
import my.project.events.StockReservedEvent;
import my.project.events.Topics;
import my.project.orderservice.repository.OrderRepository;
import my.project.orderservice.repository.ProcessedEventRepository;
import my.project.orderservice.service.PendingOrderTimeoutScheduler;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.serialization.ByteArrayDeserializer;
import org.apache.kafka.common.serialization.ByteArraySerializer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.assertj.core.api.InstanceOfAssertFactories;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.micrometer.metrics.test.autoconfigure.AutoConfigureMetrics;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.ConsumerFactory;
import org.springframework.kafka.core.DefaultKafkaProducerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.core.ProducerFactory;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/**
 * The checkout and the order saga of the Order Service: cart → stock check → PENDING order → stock reservation
 * → CONFIRMED or CANCELLED, with compensations.
 * <p>
 * Postgres and Kafka are real (Testcontainers), the HTTP API of the Cart and Product services is stubbed by WireMock.
 * The HTTP clients go through the real stack: HTTP Service Clients, Spring Cloud LoadBalancer and Resilience4j.
 * The tests play the Product Service in the saga: they read its commands and send its replies.
 */
@SpringBootTest
@AutoConfigureMockMvc
@AutoConfigureMetrics(export = false) // an in-memory registry: @SpringBootTest records no metrics by default
@Import(TestcontainersConfiguration.class)
class CheckoutIT {

    private static final Duration TIMEOUT = Duration.ofSeconds(30);
    private static final String CHECKOUT_DURATION = "order.checkout.duration";
    private static final String SAGA_DURATION = "order.saga.duration";

    /** One stub server plays both the Product and the Cart Service (their paths do not overlap). */
    @RegisterExtension
    static WireMockExtension services = WireMockExtension.newInstance()
            .options(wireMockConfig().dynamicPort())
            .build();

    @DynamicPropertySource
    static void serviceInstances(DynamicPropertyRegistry registry) {
        // Eureka is off in the tests: LoadBalancer resolves the service ids through the simple discovery client
        registry.add("spring.cloud.discovery.client.simple.instances.product-service[0].uri", services::baseUrl);
        registry.add("spring.cloud.discovery.client.simple.instances.cart-service[0].uri", services::baseUrl);
    }

    @Autowired
    private MockMvcTester mvc;

    @Autowired
    private OrderRepository orderRepository;

    @Autowired
    private ProcessedEventRepository processedEventRepository;

    @Autowired
    private PendingOrderTimeoutScheduler timeoutScheduler;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private KafkaTemplate<String, Object> kafkaTemplate;

    @Autowired
    private ProducerFactory<?, ?> producerFactory;

    @Autowired
    private ConsumerFactory<String, Object> consumerFactory;

    @Autowired
    private CircuitBreakerRegistry circuitBreakers;

    @Autowired
    private MeterRegistry meterRegistry;

    /** The meters live as long as the shared context: tests compare their values before and after. */
    private double ordersCreatedBefore;
    private Map<String, Long> checkoutsBefore;
    private Map<String, Long> sagasBefore;

    /** Every test uses its own customer (= cart id), so the orders of different tests do not mix. */
    private final long customerId = ThreadLocalRandom.current().nextLong(1, Long.MAX_VALUE);

    @BeforeEach
    void closeCircuitBreakers() {
        // the failure tests must not open a circuit breaker for the following tests
        circuitBreakers.getAllCircuitBreakers().forEach(CircuitBreaker::reset);
    }

    @BeforeEach
    void rememberMetrics() {
        ordersCreatedBefore = ordersCreated();
        checkoutsBefore = countsByOutcome(CHECKOUT_DURATION);
        sagasBefore = countsByOutcome(SAGA_DURATION);
    }

    @Test
    void acceptsPendingOrderAndStartsTheSaga() throws Exception {
        stubCart(Map.of(1L, 2, 2L, 1));
        stubAvailability(1L, "100.00", 5);
        stubAvailability(2L, "50.50", 1);

        MvcTestResult result = createOrder();

        assertThat(result).hasStatus(HttpStatus.ACCEPTED);
        assertThat(result).bodyJson().extractingPath("$.status").isEqualTo("PENDING");
        assertThat(result).bodyJson().extractingPath("$.total").convertTo(InstanceOfAssertFactories.BIG_DECIMAL)
                .isEqualByComparingTo("250.50");
        assertThat(result).bodyJson().extractingPath("$.items").asArray().hasSize(2);
        UUID orderId = idOf(result);
        assertThat(result).headers().hasValue("Location", "/api/v1/orders/" + orderId);

        assertThat(messages(Topics.INVENTORY_COMMANDS, orderId, 1).getFirst())
                .isInstanceOfSatisfying(ReserveStockCommand.class, command -> assertThat(command.items())
                        .containsExactlyInAnyOrder(new StockItem(1L, 2), new StockItem(2L, 1)));
        assertThat(messages(Topics.ORDER_EVENTS, orderId, 1).getFirst())
                .isInstanceOfSatisfying(OrderCreatedEvent.class, event -> {
                    assertThat(event.customerId()).isEqualTo(customerId);
                    assertThat(event.total()).isEqualByComparingTo("250.50");
                    assertThat(event.items()).hasSize(2);
                });
        assertThat(orderRepository.findByCustomerId(customerId)).hasSize(1);
        assertThat(ordersCreated() - ordersCreatedBefore).isEqualTo(1.0);
        assertCheckoutRecorded("success");
        assertSagasRecorded(0, 0);
    }

    @Test
    void reservedStockConfirmsTheOrderOnce() throws Exception {
        UUID orderId = pendingOrder();
        StockReservedEvent reserved = new StockReservedEvent(UUID.randomUUID(), orderId, Instant.now());

        reply(orderId, reserved);
        reply(orderId, reserved);
        awaitHandled(orderId);

        assertThat(getOrder(orderId)).bodyJson().extractingPath("$.status").isEqualTo("CONFIRMED");
        List<Object> events = messages(Topics.ORDER_EVENTS, orderId, 2);
        assertThat(events).hasExactlyElementsOfTypes(OrderCreatedEvent.class, OrderConfirmedEvent.class);
        assertThat(((OrderConfirmedEvent) events.getLast()).items())
                .singleElement().satisfies(line -> assertThat(line.price()).isEqualByComparingTo("100.00"));
        assertSagasRecorded(1, 0);
    }

    @Test
    void failedReservationCancelsTheOrderOnce() throws Exception {
        UUID orderId = pendingOrder();
        var failed = new StockReservationFailedEvent(UUID.randomUUID(), orderId, "Not enough stock for product 1", Instant.now());

        reply(orderId, failed);
        reply(orderId, failed);
        awaitHandled(orderId);

        MvcTestResult order = getOrder(orderId);
        assertThat(order).bodyJson().extractingPath("$.status").isEqualTo("CANCELLED");
        assertThat(order).bodyJson().extractingPath("$.failureReason").isEqualTo("Not enough stock for product 1");
        List<Object> events = messages(Topics.ORDER_EVENTS, orderId, 2);
        assertThat(events.getLast()).isInstanceOfSatisfying(OrderCancelledEvent.class,
                event -> assertThat(event.reason()).isEqualTo("Not enough stock for product 1"));
        assertSagasRecorded(0, 1);
    }

    @Test
    void cancellingConfirmedOrderReleasesTheStock() throws Exception {
        UUID orderId = confirmedOrder();

        MvcTestResult result = putStatus(orderId, "CANCELLED");

        assertThat(result).hasStatusOk().bodyJson().extractingPath("$.status").isEqualTo("CANCELLED");
        assertStockReleasedAndOrderCancelled(orderId);
        assertSagasRecorded(1, 0);
    }

    @Test
    void deletingConfirmedOrderReleasesTheStock() throws Exception {
        UUID orderId = confirmedOrder();

        assertThat(deleteOrder(orderId)).hasStatus(HttpStatus.NO_CONTENT);

        assertThat(getOrder(orderId)).hasStatus(HttpStatus.NOT_FOUND);
        assertThat(deleteOrder(orderId)).hasStatus(HttpStatus.NOT_FOUND);
        assertStockReleasedAndOrderCancelled(orderId);
    }

    @Test
    void lateReservationOfCancelledOrderIsReleasedOnce() throws Exception {
        UUID orderId = pendingOrder();
        assertThat(putStatus(orderId, "CANCELLED")).hasStatusOk();

        assertLateReservationIsReleasedOnce(orderId);

        assertThat(getOrder(orderId)).bodyJson().extractingPath("$.status").isEqualTo("CANCELLED");
        assertSagasRecorded(0, 1);
    }

    /** Deleted orders are hidden from ordinary queries, but the saga still has to find them. */
    @Test
    void lateReservationOfDeletedOrderIsReleasedOnce() throws Exception {
        UUID orderId = pendingOrder();
        assertThat(deleteOrder(orderId)).hasStatus(HttpStatus.NO_CONTENT);

        assertLateReservationIsReleasedOnce(orderId);

        assertThat(getOrder(orderId)).hasStatus(HttpStatus.NOT_FOUND);
        assertSagasRecorded(0, 1);
    }

    @Test
    void statusCannotBypassTheSagaOrTheShipment() throws Exception {
        UUID orderId = pendingOrder();
        assertThat(putStatus(orderId, "CONFIRMED")).hasStatus(HttpStatus.CONFLICT)
                .bodyJson().extractingPath("$.detail").asString().contains("is PENDING and cannot become CONFIRMED");
        assertThat(putStatus(orderId, "SHIPPED")).hasStatus(HttpStatus.CONFLICT);

        confirm(orderId);
        assertThat(putStatus(orderId, "PROCESSING")).hasStatusOk();
        assertThat(putStatus(orderId, "SHIPPED")).hasStatusOk();

        assertThat(putStatus(orderId, "CANCELLED")).hasStatus(HttpStatus.CONFLICT);
        assertThat(deleteOrder(orderId)).hasStatus(HttpStatus.CONFLICT);
        assertThat(getOrder(orderId)).bodyJson().extractingPath("$.status").isEqualTo("SHIPPED");
        assertThat(messages(Topics.INVENTORY_COMMANDS, orderId, 1)).hasOnlyElementsOfType(ReserveStockCommand.class);
    }

    @Test
    void timeoutCancelsOnlyExpiredPendingOrders() throws Exception {
        UUID expired = pendingOrder();
        UUID fresh = pendingOrder();
        jdbcTemplate.update("update order_entity set created_at = created_at - interval '1 hour' where id = ?", expired);

        timeoutScheduler.cancelExpiredOrders();

        assertThat(messages(Topics.ORDER_EVENTS, expired, 2).getLast()).isInstanceOfSatisfying(OrderCancelledEvent.class,
                event -> assertThat(event.reason()).isEqualTo("Stock reservation timed out"));
        MvcTestResult order = getOrder(expired);
        assertThat(order).bodyJson().extractingPath("$.status").isEqualTo("CANCELLED");
        assertThat(order).bodyJson().extractingPath("$.failureReason").isEqualTo("Stock reservation timed out");
        assertThat(getOrder(fresh)).bodyJson().extractingPath("$.status").isEqualTo("PENDING");
        assertSagasRecorded(0, 1);
    }

    @Test
    void invalidJsonGoesToDeadLetterTopicUnchanged() throws Exception {
        UUID orderId = UUID.randomUUID();
        byte[] poison = "{\"eventId\": broken".getBytes(StandardCharsets.UTF_8);
        var message = new ProducerRecord<>(Topics.INVENTORY_EVENTS, orderId.toString(), poison);
        message.headers().add("__TypeId__", StockReservedEvent.class.getName().getBytes(StandardCharsets.UTF_8));
        var rawProducerFactory = new DefaultKafkaProducerFactory<>(producerFactory.getConfigurationProperties(),
                new StringSerializer(), new ByteArraySerializer());
        try {
            new KafkaTemplate<>(rawProducerFactory).send(message).get(30, TimeUnit.SECONDS);
        } finally {
            rawProducerFactory.destroy();
        }

        try (Consumer<String, byte[]> consumer = new KafkaConsumer<>(consumerFactory.getConfigurationProperties(),
                new StringDeserializer(), new ByteArrayDeserializer())) {
            assertThat(read(consumer, Topics.dlt(Topics.INVENTORY_EVENTS), orderId, 1).getFirst()).isEqualTo(poison);
        }
    }

    @Test
    void rejectsEmptyCart() {
        stubCart(Map.of());

        assertThat(createOrder()).hasStatus(HttpStatus.UNPROCESSABLE_CONTENT);

        assertThat(orderRepository.findByCustomerId(customerId)).isEmpty();
        assertNoOrderCounted();
        assertCheckoutRecorded("empty_cart");
    }

    @Test
    void rejectsOrderWhenStockIsInsufficient() {
        stubCart(Map.of(1L, 3));
        stubAvailability(1L, "100.00", 2);

        assertThat(createOrder()).hasStatus(HttpStatus.CONFLICT);

        assertThat(orderRepository.findByCustomerId(customerId)).isEmpty();
        assertNoOrderCounted();
        assertCheckoutRecorded("insufficient_stock");
    }

    @Test
    void retriesAvailabilityCheckOnServerErrors() {
        stubCart(Map.of(1L, 1));
        services.stubFor(get("/api/v1/stocks/availability/1").willReturn(serviceUnavailable()));

        assertThat(createOrder()).hasStatus(HttpStatus.BAD_GATEWAY);

        // resilience4j.retry maxAttempts = 3: the read is idempotent, so it is retried
        services.verify(3, getRequestedFor(urlEqualTo("/api/v1/stocks/availability/1")));
        assertNoOrderCounted();
        // one checkout, however many retries it took
        assertCheckoutRecorded("upstream_error");
    }

    private void assertNoOrderCounted() {
        assertThat(ordersCreated() - ordersCreatedBefore).isZero();
    }

    /** The test recorded exactly one checkout, with the given outcome. */
    private void assertCheckoutRecorded(String expected) {
        assertThat(checkoutsBefore).containsKey(expected);
        assertThat(countsByOutcome(CHECKOUT_DURATION)).allSatisfy((outcome, count) ->
                assertThat(count - checkoutsBefore.get(outcome)).as(outcome)
                        .isEqualTo(outcome.equals(expected) ? 1 : 0));
    }

    private double ordersCreated() {
        return meterRegistry.get("orders.created").counter().count();
    }

    private void assertSagasRecorded(long confirmed, long cancelled) {
        Map<String, Long> sagas = countsByOutcome(SAGA_DURATION);
        assertThat(sagas.get("confirmed") - sagasBefore.get("confirmed")).as("confirmed").isEqualTo(confirmed);
        assertThat(sagas.get("cancelled") - sagasBefore.get("cancelled")).as("cancelled").isEqualTo(cancelled);
    }

    private void assertStockReleasedAndOrderCancelled(UUID orderId) {
        List<Object> commands = messages(Topics.INVENTORY_COMMANDS, orderId, 2);
        assertThat(commands).hasExactlyElementsOfTypes(ReserveStockCommand.class, ReleaseStockCommand.class);
        assertThat(((ReleaseStockCommand) commands.getLast()).items()).containsExactly(new StockItem(1L, 2));
        assertThat(messages(Topics.ORDER_EVENTS, orderId, 3)).hasExactlyElementsOfTypes(
                OrderCreatedEvent.class, OrderConfirmedEvent.class, OrderCancelledEvent.class);
    }

    private void assertLateReservationIsReleasedOnce(UUID orderId) throws Exception {
        // cancelled before the reply: there is nothing to release yet
        assertThat(messages(Topics.INVENTORY_COMMANDS, orderId, 1)).hasOnlyElementsOfType(ReserveStockCommand.class);
        StockReservedEvent late = new StockReservedEvent(UUID.randomUUID(), orderId, Instant.now());

        reply(orderId, late);
        reply(orderId, late);
        awaitHandled(orderId);

        List<Object> commands = messages(Topics.INVENTORY_COMMANDS, orderId, 2);
        assertThat(commands.getLast()).isInstanceOfSatisfying(ReleaseStockCommand.class,
                command -> assertThat(command.items()).containsExactly(new StockItem(1L, 2)));
        assertThat(messages(Topics.ORDER_EVENTS, orderId, 2)).hasExactlyElementsOfTypes(
                OrderCreatedEvent.class, OrderCancelledEvent.class);
    }

    private Map<String, Long> countsByOutcome(String timerName) {
        return meterRegistry.get(timerName).timers().stream()
                .collect(Collectors.toMap(timer -> timer.getId().getTag("outcome"), Timer::count));
    }

    private MvcTestResult createOrder() {
        return mvc.post().uri("/api/v1/orders")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"customerId": %d}
                        """.formatted(customerId))
                .exchange();
    }

    /** Two items of product 1 for 100.00. */
    private UUID pendingOrder() throws Exception {
        stubCart(Map.of(1L, 2));
        stubAvailability(1L, "100.00", 5);
        MvcTestResult created = createOrder();
        assertThat(created).hasStatus(HttpStatus.ACCEPTED);
        return idOf(created);
    }

    private UUID confirmedOrder() throws Exception {
        UUID orderId = pendingOrder();
        confirm(orderId);
        return orderId;
    }

    private void confirm(UUID orderId) throws Exception {
        reply(orderId, new StockReservedEvent(UUID.randomUUID(), orderId, Instant.now()));
        awaitHandled(orderId);
    }

    private static UUID idOf(MvcTestResult result) throws Exception {
        return UUID.fromString(JsonPath.read(result.getResponse().getContentAsString(), "$.id"));
    }

    private MvcTestResult getOrder(UUID orderId) {
        return mvc.get().uri("/api/v1/orders/{id}", orderId).exchange();
    }

    private MvcTestResult putStatus(UUID orderId, String status) {
        return mvc.put().uri("/api/v1/orders/{id}", orderId)
                .contentType(MediaType.APPLICATION_JSON).content('"' + status + '"').exchange();
    }

    private MvcTestResult deleteOrder(UUID orderId) {
        return mvc.delete().uri("/api/v1/orders/{id}", orderId).exchange();
    }

    /** Sends a reply of the Product Service. */
    private void reply(UUID orderId, Object event) throws Exception {
        kafkaTemplate.send(Topics.INVENTORY_EVENTS, orderId.toString(), event).get(30, TimeUnit.SECONDS);
    }

    /**
     * Waits until all replies sent before are handled: one more event with the same key goes to the same partition,
     * so it is processed after them (and it changes nothing by itself).
     */
    private void awaitHandled(UUID orderId) throws Exception {
        StockReleasedEvent marker = new StockReleasedEvent(UUID.randomUUID(), orderId, Instant.now());
        reply(orderId, marker);
        await().atMost(TIMEOUT).until(() -> processedEventRepository.existsById(marker.eventId()));
    }

    /** Waits for exactly {@code count} messages of the order in the topic. */
    private List<Object> messages(String topic, UUID orderId, int count) {
        try (Consumer<String, Object> consumer = consumerFactory.createConsumer("test", "messages")) {
            return read(consumer, topic, orderId, count);
        }
    }

    /** Reads the topic from the beginning, without a consumer group. */
    private static <V> List<V> read(Consumer<String, V> consumer, String topic, UUID orderId, int count) {
        List<TopicPartition> partitions = consumer.partitionsFor(topic).stream()
                .map(partition -> new TopicPartition(topic, partition.partition())).toList();
        consumer.assign(partitions);
        consumer.seekToBeginning(partitions);

        List<V> found = new ArrayList<>();
        await().atMost(TIMEOUT).pollInSameThread().pollInterval(Duration.ofMillis(10)).untilAsserted(() -> {
            consumer.poll(Duration.ofMillis(200)).forEach(message -> {
                if (orderId.toString().equals(message.key())) {
                    found.add(message.value());
                }
            });
            assertThat(found).hasSize(count);
        });
        return found;
    }

    private String cartPath() {
        return "/api/v1/carts/" + customerId;
    }

    private void stubCart(Map<Long, Integer> items) {
        String itemsJson = items.entrySet().stream()
                .map(item -> "\"%d\": %d".formatted(item.getKey(), item.getValue()))
                .collect(Collectors.joining(", "));
        services.stubFor(get(cartPath()).willReturn(okJson("""
                {"id": %d, "items": {%s}, "lastUpdated": "2026-01-01T10:00:00"}
                """.formatted(customerId, itemsJson))));
    }

    private void stubAvailability(long productId, String price, int quantity) {
        services.stubFor(get("/api/v1/stocks/availability/" + productId).willReturn(okJson("""
                {"id": %d, "price": %s, "quantity": %d}
                """.formatted(productId, price, quantity))));
    }
}
