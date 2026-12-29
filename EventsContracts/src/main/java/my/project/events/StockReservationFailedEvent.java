package my.project.events;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * Nothing was reserved for the order: a product is missing or out of stock.
 */
public record StockReservationFailedEvent(UUID eventId, UUID orderId, String reason, Instant occurredAt) {

    public StockReservationFailedEvent {
        Objects.requireNonNull(eventId, "eventId");
        Objects.requireNonNull(orderId, "orderId");
        Checks.requireNotBlank(reason, "reason");
        Objects.requireNonNull(occurredAt, "occurredAt");
    }
}
