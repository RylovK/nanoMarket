package my.project.orderservice.service;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import lombok.extern.slf4j.Slf4j;
import my.project.events.OrderCancelledEvent;
import my.project.events.OrderConfirmedEvent;
import my.project.events.OrderCreatedEvent;
import my.project.events.OrderLine;
import my.project.events.ReleaseStockCommand;
import my.project.events.ReserveStockCommand;
import my.project.events.StockItem;
import my.project.events.StockReleasedEvent;
import my.project.events.StockReservationFailedEvent;
import my.project.events.StockReservedEvent;
import my.project.orderservice.dto.OrderDTO;
import my.project.orderservice.entity.OrderEntity;
import my.project.orderservice.messaging.OrderSagaPublisher;
import my.project.orderservice.messaging.SagaMessage;
import org.springframework.kafka.KafkaException;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * Orchestrator of the order saga: PENDING → stock reservation → CONFIRMED or CANCELLED, with compensations.
 * <p>
 * Every step is a database transaction in {@link OrderTransitionService}, followed by the metric and the messages.
 * Deliberately not transactional: waiting for Kafka must not hold a database connection.
 */
@Slf4j
@Service
public class OrderSagaService {

    private static final String SAGA_DURATION_METRIC = "order.saga.duration";
    private static final String OUTCOME_TAG = "outcome";

    private final OrderTransitionService transitions;
    private final OrderSagaPublisher publisher;
    private final Timer confirmedTimer;
    private final Timer cancelledTimer;

    public OrderSagaService(OrderTransitionService transitions, OrderSagaPublisher publisher, MeterRegistry meterRegistry) {
        this.transitions = transitions;
        this.publisher = publisher;
        // registered at startup, so that 0 is exported before the first order: Prometheus increase() would miss it otherwise
        this.confirmedTimer = sagaTimer(meterRegistry, "confirmed");
        this.cancelledTimer = sagaTimer(meterRegistry, "cancelled");
    }

    private static Timer sagaTimer(MeterRegistry meterRegistry, String outcome) {
        return Timer.builder(SAGA_DURATION_METRIC)
                .description("Time an order spends in PENDING, from the checkout to the outcome of the saga")
                .tag(OUTCOME_TAG, outcome)
                .register(meterRegistry);
    }

    /**
     * Starts the saga of a saved order. The event goes first: once the command is sent, the reply
     * and {@code OrderConfirmedEvent} may overtake it.
     *
     * @throws KafkaException if the messages were not sent. They are not repeated, because the customer sees an error
     *                        and may order again; the order stays PENDING until the timeout cancels it.
     */
    public void start(OrderDTO order) {
        publisher.send(List.of(
                SagaMessage.orderEvent(order.id(), new OrderCreatedEvent(UUID.randomUUID(), order.id(),
                        order.customerId(), orderLines(order), order.total(), Instant.now())),
                SagaMessage.inventoryCommand(order.id(), new ReserveStockCommand(UUID.randomUUID(), order.id(),
                        stockItems(order), Instant.now()))));
    }

    public void stockReserved(StockReservedEvent event) {
        onEvent(event.eventId(), event.orderId(), () -> transitions.stockReserved(event));
    }

    public void reservationFailed(StockReservationFailedEvent event) {
        onEvent(event.eventId(), event.orderId(), () -> transitions.reservationFailed(event));
    }

    public void stockReleased(StockReleasedEvent event) {
        if (transitions.stockReleased(event)) {
            log.info("Order {}: the stock is released, compensation completed", event.orderId());
        }
    }

    /**
     * Changes the status on request.
     *
     * @throws my.project.orderservice.exception.OrderNotFoundException       if there is no such order
     * @throws my.project.orderservice.exception.OrderStatusConflictException if the order cannot take the status
     */
    public OrderDTO changeStatus(UUID orderId, OrderEntity.Status newStatus) {
        OrderTransition transition = transitions.changeStatus(orderId, newStatus);
        completeWithoutRedelivery(transition);
        return transition.order();
    }

    /** Hides the order and cancels it if it is still active, see {@link #changeStatus} for the exceptions. */
    public void delete(UUID orderId) {
        changeStatus(orderId, OrderEntity.Status.DELETED);
    }

    /** Cancels the order if it is still PENDING. */
    public void cancelPending(UUID orderId, String reason) {
        completeWithoutRedelivery(transitions.cancelPending(orderId, reason));
    }

    /**
     * If the messages cannot be sent, the exception makes Kafka deliver the event again. It is marked as processed
     * by then, so the redelivery only repeats the messages.
     */
    private void onEvent(UUID eventId, UUID orderId, Supplier<Optional<OrderTransition>> change) {
        if (publisher.resend(eventId)) {
            return;
        }
        change.get().ifPresentOrElse(
                transition -> {
                    recordDuration(transition);
                    publisher.sendOrRemember(eventId, messages(transition));
                },
                () -> log.info("Event {} of order {} is a duplicate, skipped", eventId, orderId));
    }

    /** The change is committed and nobody repeats the request: the scheduler sends the remembered messages later. */
    private void completeWithoutRedelivery(OrderTransition transition) {
        recordDuration(transition);
        try {
            publisher.sendOrRemember(UUID.randomUUID(), messages(transition));
        } catch (KafkaException e) {
            log.warn("Order {} is {}, its messages will be sent later", transition.order().id(),
                    transition.order().status(), e);
        }
    }

    private void recordDuration(OrderTransition transition) {
        switch (transition.transition()) {
            case CONFIRMED -> confirmedTimer.record(transition.age());
            case PENDING_CANCELLED -> cancelledTimer.record(transition.age());
            case NONE, RESERVED_CANCELLED, RESERVED_TOO_LATE -> { /* the saga has finished before */ }
        }
    }

    private static List<SagaMessage> messages(OrderTransition transition) {
        OrderDTO order = transition.order();
        log.info("Order {}: {}, now {}", order.id(), transition.transition(), order.status());
        return switch (transition.transition()) {
            case NONE -> List.of();
            case CONFIRMED -> List.of(confirmed(order));
            case PENDING_CANCELLED -> List.of(cancelled(order));
            case RESERVED_CANCELLED -> List.of(releaseStock(order), cancelled(order));
            case RESERVED_TOO_LATE -> List.of(releaseStock(order));
        };
    }

    private static SagaMessage confirmed(OrderDTO order) {
        return SagaMessage.orderEvent(order.id(), new OrderConfirmedEvent(UUID.randomUUID(), order.id(),
                order.customerId(), orderLines(order), order.total(), Instant.now()));
    }

    private static SagaMessage cancelled(OrderDTO order) {
        return SagaMessage.orderEvent(order.id(), new OrderCancelledEvent(UUID.randomUUID(), order.id(),
                order.customerId(), order.failureReason(), Instant.now()));
    }

    private static SagaMessage releaseStock(OrderDTO order) {
        return SagaMessage.inventoryCommand(order.id(), new ReleaseStockCommand(UUID.randomUUID(), order.id(),
                stockItems(order), Instant.now()));
    }

    private static List<StockItem> stockItems(OrderDTO order) {
        return order.items().stream().map(item -> new StockItem(item.productId(), item.quantity())).toList();
    }

    private static List<OrderLine> orderLines(OrderDTO order) {
        return order.items().stream()
                .map(item -> new OrderLine(item.productId(), item.quantity(), item.price())).toList();
    }
}
