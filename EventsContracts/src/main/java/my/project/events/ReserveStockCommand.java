package my.project.events;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * Asks to reserve all items of an order, or none of them.
 */
public record ReserveStockCommand(UUID eventId, UUID orderId, List<StockItem> items, Instant occurredAt) {

    public ReserveStockCommand {
        Objects.requireNonNull(eventId, "eventId");
        Objects.requireNonNull(orderId, "orderId");
        items = Checks.nonEmptyCopy(items, "items");
        Objects.requireNonNull(occurredAt, "occurredAt");
    }
}
