package my.project.events;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * The reserved items of the order are back in the stock.
 */
public record StockReleasedEvent(UUID eventId, UUID orderId, Instant occurredAt) {

    public StockReleasedEvent {
        Objects.requireNonNull(eventId, "eventId");
        Objects.requireNonNull(orderId, "orderId");
        Objects.requireNonNull(occurredAt, "occurredAt");
    }
}
