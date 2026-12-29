package my.project.events;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * The order is cancelled: by the customer, by a timeout or because the reservation failed.
 */
public record OrderCancelledEvent(UUID eventId, UUID orderId, Long customerId, String reason, Instant occurredAt) {

    public OrderCancelledEvent {
        Objects.requireNonNull(eventId, "eventId");
        Objects.requireNonNull(orderId, "orderId");
        Objects.requireNonNull(customerId, "customerId");
        Checks.requireNotBlank(reason, "reason");
        Objects.requireNonNull(occurredAt, "occurredAt");
    }
}
