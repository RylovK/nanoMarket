package my.project.orderservice.service;

import my.project.orderservice.dto.Cart;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.service.annotation.DeleteExchange;
import org.springframework.web.service.annotation.GetExchange;
import org.springframework.web.service.annotation.HttpExchange;

/**
 * Declarative HTTP client for the Cart Service: retrieves and clears a cart by its ID.
 * Registered in the "cart-service" group, see {@link my.project.orderservice.config.HttpClientsConfig}.
 */
@HttpExchange("/api/v1/carts")
public interface CartClient {

    /**
     * Retrieves a cart by its unique identifier.
     *
     * @param cartId the unique identifier of the cart
     * @return the {@link Cart}
     */
    @GetExchange("/{cartId}")
    Cart getCart(@PathVariable Long cartId);

    /**
     * Clears a cart by its unique identifier.
     * This operation typically removes all items from the cart.
     *
     * @param cartId the unique identifier of the cart to clear
     */
    @DeleteExchange("/{cartId}")
    void clearCart(@PathVariable Long cartId);
}
