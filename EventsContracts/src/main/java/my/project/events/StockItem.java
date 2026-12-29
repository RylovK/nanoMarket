package my.project.events;

import java.util.Objects;

/**
 * Quantity of one product to reserve or release.
 */
public record StockItem(Long productId, int quantity) {

    public StockItem {
        Objects.requireNonNull(productId, "productId");
        Checks.requirePositive(quantity, "quantity");
    }
}
