package my.project.orderservice.client;

import my.project.orderservice.dto.Cart;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.service.annotation.GetExchange;
import org.springframework.web.service.annotation.HttpExchange;

/**
 * Declarative HTTP client for the Cart Service: retrieves a cart by its ID.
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
}
