package my.project.events;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * The order is accepted and waits for the stock reservation.
 */
public record OrderCreatedEvent(UUID eventId, UUID orderId, Long customerId, List<OrderLine> items, BigDecimal total,
                                Instant occurredAt) {

    public OrderCreatedEvent {
        Objects.requireNonNull(eventId, "eventId");
        Objects.requireNonNull(orderId, "orderId");
        Objects.requireNonNull(customerId, "customerId");
        items = Checks.nonEmptyCopy(items, "items");
        Objects.requireNonNull(total, "total");
        Objects.requireNonNull(occurredAt, "occurredAt");
    }
}
