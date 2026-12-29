package my.project.orderservice.service.impl;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.MockClock;
import io.micrometer.core.instrument.Timer;
import io.micrometer.core.instrument.simple.SimpleConfig;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import my.project.orderservice.dto.OrderDTO;
import my.project.orderservice.dto.OrderRequest;
import my.project.orderservice.entity.OrderEntity;
import my.project.orderservice.exception.EmptyCartException;
import my.project.orderservice.exception.InsufficientStockException;
import my.project.orderservice.exception.ServiceUnavailableException;
import my.project.orderservice.service.OrderSagaService;
import my.project.orderservice.service.OrderService;
import my.project.orderservice.service.ProductReservationService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.kafka.KafkaException;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class CheckoutServiceImplTest {

    private static final long CUSTOMER_ID = 7L;
    private static final OrderRequest REQUEST = new OrderRequest(CUSTOMER_ID);

    @Mock
    private ProductReservationService productReservationService;
    @Mock
    private OrderService orderService;
    @Mock
    private OrderSagaService orderSagaService;

    private final MockClock clock = new MockClock();
    private final MeterRegistry meterRegistry = new SimpleMeterRegistry(SimpleConfig.DEFAULT, clock);

    private final OrderEntity orderEntity = new OrderEntity(CUSTOMER_ID);
    private final OrderDTO created = new OrderDTO(UUID.randomUUID(), CUSTOMER_ID, BigDecimal.TEN,
            OrderEntity.Status.PENDING, null, List.of());

    private CheckoutServiceImpl service;

    @BeforeEach
    void createService() {
        service = new CheckoutServiceImpl(productReservationService, orderService, orderSagaService, meterRegistry);
    }

    @Test
    void metricsAreExportedBeforeTheFirstCheckout() {
        assertThat(ordersCreated()).isZero();
        assertThat(checkoutsByOutcome()).isEqualTo(
                Map.of("success", 0L, "empty_cart", 0L, "insufficient_stock", 0L, "upstream_error", 0L));
    }

    @Test
    void createsOrderAndTimesTheWholeCheckout() {
        when(productReservationService.buildPendingOrder(REQUEST)).thenAnswer(_ -> {
            clock.add(Duration.ofMillis(200));
            return orderEntity;
        });
        when(orderService.createOrder(orderEntity)).thenAnswer(_ -> {
            clock.add(Duration.ofMillis(100));
            return created;
        });
        doAnswer(_ -> {
            clock.add(Duration.ofMillis(50));
            return null;
        }).when(orderSagaService).start(created);

        assertThat(service.placeOrder(REQUEST)).isSameAs(created);

        assertThat(ordersCreated()).isEqualTo(1);
        assertOnlyOutcome("success");
        assertThat(meterRegistry.get("order.checkout.duration").tag("outcome", "success").timer()
                .totalTime(TimeUnit.MILLISECONDS)).isEqualTo(350);
    }

    @Test
    void recordsEmptyCart() {
        assertReservationFailureIsRecorded(new EmptyCartException(CUSTOMER_ID), "empty_cart");
    }

    @Test
    void recordsInsufficientStock() {
        assertReservationFailureIsRecorded(new InsufficientStockException(1L, 3, 2), "insufficient_stock");
    }

    @Test
    void recordsUnavailableServiceAsUpstreamError() {
        assertReservationFailureIsRecorded(
                new ServiceUnavailableException("product-service", new IllegalStateException()), "upstream_error");
    }

    @Test
    void recordsDatabaseFailureAsUpstreamError() {
        var failure = new DataAccessResourceFailureException("Connection refused");
        when(productReservationService.buildPendingOrder(REQUEST)).thenReturn(orderEntity);
        when(orderService.createOrder(orderEntity)).thenThrow(failure);

        assertThatThrownBy(() -> service.placeOrder(REQUEST)).isSameAs(failure);

        assertThat(ordersCreated()).isZero();
        assertOnlyOutcome("upstream_error");
    }

    @Test
    void recordsKafkaFailureAsUpstreamError() {
        var failure = new KafkaException("Broker is down");
        when(productReservationService.buildPendingOrder(REQUEST)).thenReturn(orderEntity);
        when(orderService.createOrder(orderEntity)).thenReturn(created);
        doThrow(failure).when(orderSagaService).start(created);

        assertThatThrownBy(() -> service.placeOrder(REQUEST)).isSameAs(failure);

        assertThat(ordersCreated()).isZero();
        assertOnlyOutcome("upstream_error");
    }

    private void assertReservationFailureIsRecorded(RuntimeException failure, String outcome) {
        when(productReservationService.buildPendingOrder(REQUEST)).thenThrow(failure);

        assertThatThrownBy(() -> service.placeOrder(REQUEST)).isSameAs(failure);

        verifyNoInteractions(orderService, orderSagaService);
        assertThat(ordersCreated()).isZero();
        assertOnlyOutcome(outcome);
    }

    /** One checkout is recorded, and only with the given outcome. */
    private void assertOnlyOutcome(String expected) {
        assertThat(checkoutsByOutcome()).allSatisfy((outcome, count) ->
                assertThat(count).as(outcome).isEqualTo(outcome.equals(expected) ? 1 : 0));
        assertThat(checkoutsByOutcome()).containsKey(expected);
    }

    private double ordersCreated() {
        return meterRegistry.get("orders.created").counter().count();
    }

    private Map<String, Long> checkoutsByOutcome() {
        return meterRegistry.get("order.checkout.duration").timers().stream()
                .collect(Collectors.toMap(timer -> timer.getId().getTag("outcome"), Timer::count));
    }
}
