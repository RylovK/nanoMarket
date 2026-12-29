package my.project.events;

import org.apache.kafka.common.header.Headers;
import org.apache.kafka.common.header.internals.RecordHeaders;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.kafka.support.serializer.JacksonJsonDeserializer;
import org.springframework.kafka.support.serializer.JacksonJsonSerializer;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatNullPointerException;
import static org.junit.jupiter.params.provider.Arguments.argumentSet;

class EventsContractsSerializationTest {

    private static final String TOPIC = "test";
    private static final String TYPE_HEADER = "__TypeId__";

    private static final UUID EVENT_ID = UUID.fromString("0b0f4c1e-6d0a-4a51-9f0e-1f8f2d6f7a01");
    private static final UUID ORDER_ID = UUID.fromString("7c9e6679-7425-40de-944b-e07fc1f90ae7");
    private static final Long CUSTOMER_ID = 42L;
    private static final Instant NOW = Instant.parse("2026-12-26T10:15:30.123456789Z");
    private static final BigDecimal TOTAL = new BigDecimal("139.70");
    private static final List<StockItem> STOCK_ITEMS = List.of(new StockItem(1L, 2), new StockItem(2L, 1));
    private static final List<OrderLine> ORDER_LINES = List.of(
            new OrderLine(1L, 2, new BigDecimal("19.90")),
            new OrderLine(2L, 1, new BigDecimal("99.90")));

    private final JacksonJsonSerializer<Object> serializer = new JacksonJsonSerializer<>();
    private final JacksonJsonDeserializer<Object> deserializer = new JacksonJsonDeserializer<>();

    @BeforeEach
    void configure() {
        // the same setting as in the consumers: the target type comes from the header, only our package is trusted
        serializer.configure(Map.of(), false);
        deserializer.configure(Map.of(JacksonJsonDeserializer.TRUSTED_PACKAGES, "my.project.events"), false);
    }

    @AfterEach
    void close() {
        serializer.close();
        deserializer.close();
    }

    static Stream<Object> messages() {
        return Stream.of(
                new ReserveStockCommand(EVENT_ID, ORDER_ID, STOCK_ITEMS, NOW),
                new ReleaseStockCommand(EVENT_ID, ORDER_ID, STOCK_ITEMS, NOW),
                new StockReservedEvent(EVENT_ID, ORDER_ID, NOW),
                new StockReservationFailedEvent(EVENT_ID, ORDER_ID, "Product 1 is out of stock", NOW),
                new StockReleasedEvent(EVENT_ID, ORDER_ID, NOW),
                new OrderCreatedEvent(EVENT_ID, ORDER_ID, CUSTOMER_ID, ORDER_LINES, TOTAL, NOW),
                new OrderConfirmedEvent(EVENT_ID, ORDER_ID, CUSTOMER_ID, ORDER_LINES, TOTAL, NOW),
                new OrderCancelledEvent(EVENT_ID, ORDER_ID, CUSTOMER_ID, "Cancelled by the customer", NOW));
    }

    @ParameterizedTest
    @MethodSource("messages")
    void survivesJsonRoundTrip(Object message) {
        Headers headers = new RecordHeaders();

        byte[] json = serializer.serialize(TOPIC, headers, message);

        assertThat(new String(headers.lastHeader(TYPE_HEADER).value(), StandardCharsets.UTF_8))
                .isEqualTo(message.getClass().getName());
        // record equality covers every component: UUID, Instant with nanoseconds, BigDecimal with scale, nested lists
        assertThat(deserializer.deserialize(TOPIC, headers, json))
                .isExactlyInstanceOf(message.getClass())
                .isEqualTo(message);
    }

    @Test
    void writesReadableJson() {
        byte[] json = serializer.serialize(TOPIC, new RecordHeaders(),
                new OrderConfirmedEvent(EVENT_ID, ORDER_ID, CUSTOMER_ID, ORDER_LINES, TOTAL, NOW));

        assertThat(new String(json, StandardCharsets.UTF_8))
                .contains("\"orderId\":\"" + ORDER_ID + "\"")
                .contains("\"occurredAt\":\"" + NOW + "\"")
                .contains("\"price\":19.90")
                .contains("\"total\":139.70");
    }

    static Stream<Arguments> nullComponents() {
        return Stream.of(
                nullCase("StockItem", "productId", () -> new StockItem(null, 1)),

                nullCase("OrderLine", "productId", () -> new OrderLine(null, 1, BigDecimal.ONE)),
                nullCase("OrderLine", "price", () -> new OrderLine(1L, 1, null)),

                nullCase("ReserveStockCommand", "eventId",
                        () -> new ReserveStockCommand(null, ORDER_ID, STOCK_ITEMS, NOW)),
                nullCase("ReserveStockCommand", "orderId",
                        () -> new ReserveStockCommand(EVENT_ID, null, STOCK_ITEMS, NOW)),
                nullCase("ReserveStockCommand", "items",
                        () -> new ReserveStockCommand(EVENT_ID, ORDER_ID, null, NOW)),
                nullCase("ReserveStockCommand", "occurredAt",
                        () -> new ReserveStockCommand(EVENT_ID, ORDER_ID, STOCK_ITEMS, null)),

                nullCase("ReleaseStockCommand", "eventId",
                        () -> new ReleaseStockCommand(null, ORDER_ID, STOCK_ITEMS, NOW)),
                nullCase("ReleaseStockCommand", "orderId",
                        () -> new ReleaseStockCommand(EVENT_ID, null, STOCK_ITEMS, NOW)),
                nullCase("ReleaseStockCommand", "items",
                        () -> new ReleaseStockCommand(EVENT_ID, ORDER_ID, null, NOW)),
                nullCase("ReleaseStockCommand", "occurredAt",
                        () -> new ReleaseStockCommand(EVENT_ID, ORDER_ID, STOCK_ITEMS, null)),

                nullCase("StockReservedEvent", "eventId", () -> new StockReservedEvent(null, ORDER_ID, NOW)),
                nullCase("StockReservedEvent", "orderId", () -> new StockReservedEvent(EVENT_ID, null, NOW)),
                nullCase("StockReservedEvent", "occurredAt", () -> new StockReservedEvent(EVENT_ID, ORDER_ID, null)),

                nullCase("StockReservationFailedEvent", "eventId",
                        () -> new StockReservationFailedEvent(null, ORDER_ID, "reason", NOW)),
                nullCase("StockReservationFailedEvent", "orderId",
                        () -> new StockReservationFailedEvent(EVENT_ID, null, "reason", NOW)),
                nullCase("StockReservationFailedEvent", "reason",
                        () -> new StockReservationFailedEvent(EVENT_ID, ORDER_ID, null, NOW)),
                nullCase("StockReservationFailedEvent", "occurredAt",
                        () -> new StockReservationFailedEvent(EVENT_ID, ORDER_ID, "reason", null)),

                nullCase("StockReleasedEvent", "eventId", () -> new StockReleasedEvent(null, ORDER_ID, NOW)),
                nullCase("StockReleasedEvent", "orderId", () -> new StockReleasedEvent(EVENT_ID, null, NOW)),
                nullCase("StockReleasedEvent", "occurredAt", () -> new StockReleasedEvent(EVENT_ID, ORDER_ID, null)),

                nullCase("OrderCreatedEvent", "eventId",
                        () -> new OrderCreatedEvent(null, ORDER_ID, CUSTOMER_ID, ORDER_LINES, TOTAL, NOW)),
                nullCase("OrderCreatedEvent", "orderId",
                        () -> new OrderCreatedEvent(EVENT_ID, null, CUSTOMER_ID, ORDER_LINES, TOTAL, NOW)),
                nullCase("OrderCreatedEvent", "customerId",
                        () -> new OrderCreatedEvent(EVENT_ID, ORDER_ID, null, ORDER_LINES, TOTAL, NOW)),
                nullCase("OrderCreatedEvent", "items",
                        () -> new OrderCreatedEvent(EVENT_ID, ORDER_ID, CUSTOMER_ID, null, TOTAL, NOW)),
                nullCase("OrderCreatedEvent", "total",
                        () -> new OrderCreatedEvent(EVENT_ID, ORDER_ID, CUSTOMER_ID, ORDER_LINES, null, NOW)),
                nullCase("OrderCreatedEvent", "occurredAt",
                        () -> new OrderCreatedEvent(EVENT_ID, ORDER_ID, CUSTOMER_ID, ORDER_LINES, TOTAL, null)),

                nullCase("OrderConfirmedEvent", "eventId",
                        () -> new OrderConfirmedEvent(null, ORDER_ID, CUSTOMER_ID, ORDER_LINES, TOTAL, NOW)),
                nullCase("OrderConfirmedEvent", "orderId",
                        () -> new OrderConfirmedEvent(EVENT_ID, null, CUSTOMER_ID, ORDER_LINES, TOTAL, NOW)),
                nullCase("OrderConfirmedEvent", "customerId",
                        () -> new OrderConfirmedEvent(EVENT_ID, ORDER_ID, null, ORDER_LINES, TOTAL, NOW)),
                nullCase("OrderConfirmedEvent", "items",
                        () -> new OrderConfirmedEvent(EVENT_ID, ORDER_ID, CUSTOMER_ID, null, TOTAL, NOW)),
                nullCase("OrderConfirmedEvent", "total",
                        () -> new OrderConfirmedEvent(EVENT_ID, ORDER_ID, CUSTOMER_ID, ORDER_LINES, null, NOW)),
                nullCase("OrderConfirmedEvent", "occurredAt",
                        () -> new OrderConfirmedEvent(EVENT_ID, ORDER_ID, CUSTOMER_ID, ORDER_LINES, TOTAL, null)),

                nullCase("OrderCancelledEvent", "eventId",
                        () -> new OrderCancelledEvent(null, ORDER_ID, CUSTOMER_ID, "reason", NOW)),
                nullCase("OrderCancelledEvent", "orderId",
                        () -> new OrderCancelledEvent(EVENT_ID, null, CUSTOMER_ID, "reason", NOW)),
                nullCase("OrderCancelledEvent", "customerId",
                        () -> new OrderCancelledEvent(EVENT_ID, ORDER_ID, null, "reason", NOW)),
                nullCase("OrderCancelledEvent", "reason",
                        () -> new OrderCancelledEvent(EVENT_ID, ORDER_ID, CUSTOMER_ID, null, NOW)),
                nullCase("OrderCancelledEvent", "occurredAt",
                        () -> new OrderCancelledEvent(EVENT_ID, ORDER_ID, CUSTOMER_ID, "reason", null)));
    }

    @ParameterizedTest
    @MethodSource("nullComponents")
    void rejectsNull(String component, ThrowingCallable constructor) {
        assertThatNullPointerException().isThrownBy(constructor).withMessage(component);
    }

    static Stream<Arguments> invalidComponents() {
        return Stream.of(
                invalidCase("StockItem: zero quantity", "quantity", () -> new StockItem(1L, 0)),
                invalidCase("StockItem: negative quantity", "quantity", () -> new StockItem(1L, -1)),
                invalidCase("OrderLine: zero quantity", "quantity", () -> new OrderLine(1L, 0, BigDecimal.ONE)),
                invalidCase("OrderLine: negative quantity", "quantity", () -> new OrderLine(1L, -1, BigDecimal.ONE)),
                invalidCase("OrderLine: negative price", "price",
                        () -> new OrderLine(1L, 1, new BigDecimal("-0.01"))),
                invalidCase("ReserveStockCommand: no items", "items",
                        () -> new ReserveStockCommand(EVENT_ID, ORDER_ID, List.of(), NOW)),
                invalidCase("ReleaseStockCommand: no items", "items",
                        () -> new ReleaseStockCommand(EVENT_ID, ORDER_ID, List.of(), NOW)),
                invalidCase("OrderCreatedEvent: no items", "items",
                        () -> new OrderCreatedEvent(EVENT_ID, ORDER_ID, CUSTOMER_ID, List.of(), TOTAL, NOW)),
                invalidCase("OrderConfirmedEvent: no items", "items",
                        () -> new OrderConfirmedEvent(EVENT_ID, ORDER_ID, CUSTOMER_ID, List.of(), TOTAL, NOW)),
                invalidCase("StockReservationFailedEvent: blank reason", "reason",
                        () -> new StockReservationFailedEvent(EVENT_ID, ORDER_ID, " ", NOW)),
                invalidCase("OrderCancelledEvent: blank reason", "reason",
                        () -> new OrderCancelledEvent(EVENT_ID, ORDER_ID, CUSTOMER_ID, " ", NOW)));
    }

    @ParameterizedTest
    @MethodSource("invalidComponents")
    void rejectsInvalidValue(String component, ThrowingCallable constructor) {
        assertThatIllegalArgumentException().isThrownBy(constructor).withMessageStartingWith(component + " must");
    }

    @Test
    void acceptsZeroPrice() {
        assertThat(new OrderLine(1L, 1, BigDecimal.ZERO).price()).isZero();
    }

    @Test
    void copiesItems() {
        List<StockItem> stockItems = new ArrayList<>(STOCK_ITEMS);
        List<OrderLine> orderLines = new ArrayList<>(ORDER_LINES);
        var reserve = new ReserveStockCommand(EVENT_ID, ORDER_ID, stockItems, NOW);
        var release = new ReleaseStockCommand(EVENT_ID, ORDER_ID, stockItems, NOW);
        var created = new OrderCreatedEvent(EVENT_ID, ORDER_ID, CUSTOMER_ID, orderLines, TOTAL, NOW);
        var confirmed = new OrderConfirmedEvent(EVENT_ID, ORDER_ID, CUSTOMER_ID, orderLines, TOTAL, NOW);

        stockItems.clear();
        orderLines.clear();

        assertThat(reserve.items()).isEqualTo(STOCK_ITEMS).isUnmodifiable();
        assertThat(release.items()).isEqualTo(STOCK_ITEMS).isUnmodifiable();
        assertThat(created.items()).isEqualTo(ORDER_LINES).isUnmodifiable();
        assertThat(confirmed.items()).isEqualTo(ORDER_LINES).isUnmodifiable();
    }

    @Test
    void namesDeadLetterTopics() {
        assertThat(Topics.dlt(Topics.INVENTORY_COMMANDS)).isEqualTo("inventory.commands.dlt");
        assertThat(Topics.dlt(Topics.INVENTORY_EVENTS)).isEqualTo("inventory.events.dlt");
        assertThat(Topics.dlt(Topics.ORDER_EVENTS)).isEqualTo("order.events.dlt");
    }

    private static Arguments nullCase(String type, String component, ThrowingCallable constructor) {
        return argumentSet(type + ": " + component, component, constructor);
    }

    private static Arguments invalidCase(String name, String component, ThrowingCallable constructor) {
        return argumentSet(name, component, constructor);
    }
}
