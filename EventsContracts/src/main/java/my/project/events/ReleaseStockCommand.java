package my.project.events;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * Compensation: asks to return the reserved items of a cancelled order to the stock.
 */
public record ReleaseStockCommand(UUID eventId, UUID orderId, List<StockItem> items, Instant occurredAt) {

    public ReleaseStockCommand {
        Objects.requireNonNull(eventId, "eventId");
        Objects.requireNonNull(orderId, "orderId");
        items = Checks.nonEmptyCopy(items, "items");
        Objects.requireNonNull(occurredAt, "occurredAt");
    }
}
