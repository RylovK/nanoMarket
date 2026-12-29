package my.project.events;

import java.math.BigDecimal;
import java.util.Objects;

/**
 * One product of an order with the unit price at checkout time.
 */
public record OrderLine(Long productId, int quantity, BigDecimal price) {

    public OrderLine {
        Objects.requireNonNull(productId, "productId");
        Checks.requirePositive(quantity, "quantity");
        Objects.requireNonNull(price, "price");
        if (price.signum() < 0) {
            throw new IllegalArgumentException("price must not be negative: " + price);
        }
    }
}
