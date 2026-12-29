package my.project.orderservice.service;

import lombok.RequiredArgsConstructor;
import my.project.events.StockReleasedEvent;
import my.project.events.StockReservationFailedEvent;
import my.project.events.StockReservedEvent;
import my.project.orderservice.entity.OrderEntity;
import my.project.orderservice.exception.OrderNotFoundException;
import my.project.orderservice.mapper.OrderMapper;
import my.project.orderservice.repository.OrderRepository;
import my.project.orderservice.repository.ProcessedEventRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;

/**
 * Database part of the order saga: every method is one short transaction and sends nothing.
 * A separate bean, because {@code @Transactional} works only on calls through the Spring proxy, and
 * {@link OrderSagaService} may publish messages only after the commit.
 * <p>
 * Changes are saved by dirty checking. If the order was changed concurrently, the commit fails
 * with an {@code OptimisticLockingFailureException} and nothing is changed, the "processed" mark included.
 */
@Service
@RequiredArgsConstructor
public class OrderTransitionService {

    private static final String CANCELLED_REASON = "Cancelled on request";
    private static final String DELETED_REASON = "Deleted on request";

    private final OrderRepository orderRepository;
    private final ProcessedEventRepository processedEventRepository;
    private final OrderMapper orderMapper;

    /** @return empty if the event is a duplicate */
    @Transactional
    public Optional<OrderTransition> stockReserved(StockReservedEvent event) {
        return onEvent(event.eventId(), event.orderId(), OrderEntity::confirm);
    }

    /** @return empty if the event is a duplicate */
    @Transactional
    public Optional<OrderTransition> reservationFailed(StockReservationFailedEvent event) {
        return onEvent(event.eventId(), event.orderId(), order -> order.cancelPending(event.reason()));
    }

    /** @return {@code false} if the event is a duplicate */
    @Transactional
    public boolean stockReleased(StockReleasedEvent event) {
        return markProcessed(event.eventId());
    }

    /** Status change requested over REST. */
    @Transactional
    public OrderTransition changeStatus(UUID orderId, OrderEntity.Status newStatus) {
        return apply(find(orderId), order -> switch (newStatus) {
            case CANCELLED -> order.cancel(CANCELLED_REASON);
            case DELETED -> order.delete(DELETED_REASON);
            case PENDING, CONFIRMED, PROCESSING, SHIPPED, DELIVERED -> order.advanceTo(newStatus);
        });
    }

    @Transactional
    public OrderTransition cancelPending(UUID orderId, String reason) {
        return apply(find(orderId), order -> order.cancelPending(reason));
    }

    @Transactional(readOnly = true)
    public List<UUID> findPendingCreatedBefore(LocalDateTime createdBefore) {
        return orderRepository.findPendingIdsCreatedBefore(createdBefore);
    }

    private Optional<OrderTransition> onEvent(UUID eventId, UUID orderId,
                                              Function<OrderEntity, OrderEntity.Transition> change) {
        if (!markProcessed(eventId)) {
            return Optional.empty();
        }
        // an order is committed before its command is sent, so this is not a matter of time: no retries, dead-letter topic
        OrderEntity order = orderRepository.findByIdIncludingDeleted(orderId)
                .orElseThrow(() -> new IllegalArgumentException("Inventory event for an unknown order " + orderId));
        return Optional.of(apply(order, change));
    }

    private boolean markProcessed(UUID eventId) {
        return processedEventRepository.tryMarkProcessed(eventId) == 1;
    }

    private OrderEntity find(UUID orderId) {
        return orderRepository.findWithItemsById(orderId).orElseThrow(() -> new OrderNotFoundException(orderId));
    }

    private OrderTransition apply(OrderEntity order, Function<OrderEntity, OrderEntity.Transition> change) {
        OrderEntity.Transition transition = change.apply(order);
        Duration age = Duration.between(order.getCreatedAt(), LocalDateTime.now());
        return new OrderTransition(orderMapper.toOrderDTO(order), transition,
                age.isNegative() ? Duration.ZERO : age); // the clocks of two instances may differ
    }
}
