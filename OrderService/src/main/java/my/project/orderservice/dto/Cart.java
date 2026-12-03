package my.project.orderservice.dto;

import java.time.LocalDateTime;
import java.util.Map;

/**
 * Shopping cart as returned by the Cart Service: a unique identifier,
 * a map of product items (product id to quantity), and the last updated timestamp.
 *
 * @param items product id to quantity, never {@code null}
 */
public record Cart(Long id, Map<Long, Integer> items, LocalDateTime lastUpdated) {

    public Cart {
        items = items == null ? Map.of() : Map.copyOf(items);
    }
}
