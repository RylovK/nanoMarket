package my.project.events;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * All items of the order are reserved.
 */
public record StockReservedEvent(UUID eventId, UUID orderId, Instant occurredAt) {

    public StockReservedEvent {
        Objects.requireNonNull(eventId, "eventId");
        Objects.requireNonNull(orderId, "orderId");
        Objects.requireNonNull(occurredAt, "occurredAt");
    }
}
