package my.project.orderservice.client;

import io.github.resilience4j.circuitbreaker.annotation.CircuitBreaker;
import io.github.resilience4j.retry.annotation.Retry;
import lombok.RequiredArgsConstructor;
import my.project.orderservice.dto.Cart;
import my.project.orderservice.exception.ServiceUnavailableException;
import org.springframework.stereotype.Component;

import java.util.function.Supplier;

/**
 * Resilient access to the Cart Service: wraps {@link CartClient} with Resilience4j.
 * Settings are in {@code order-service.yml} ({@code resilience4j.*}, instance "cart-service").
 *
 * @see ProductGateway why the annotations are on a separate bean
 */
@Component
@RequiredArgsConstructor
public class CartGateway {

    private static final String CART_SERVICE = "cart-service";

    private final CartClient cartClient;

    @Retry(name = CART_SERVICE)
    @CircuitBreaker(name = CART_SERVICE)
    public Cart getCart(Long cartId) {
        return call(CART_SERVICE, () -> cartClient.getCart(cartId));
    }

    /** Retried: deleting a cart is idempotent. */
    @Retry(name = CART_SERVICE)
    @CircuitBreaker(name = CART_SERVICE)
    public void clearCart(Long cartId) {
        call(CART_SERVICE, () -> {
            cartClient.clearCart(cartId);
            return null;
        });
    }

    /**
     * Spring Cloud LoadBalancer throws {@link IllegalStateException} when Eureka has no instance of the service.
     * It is translated, so the client gets 503 instead of 500 (the circuit breaker still counts it as a failure).
     */
    private static <T> T call(String serviceId, Supplier<T> call) {
        try {
            return call.get();
        } catch (IllegalStateException e) {
            throw new ServiceUnavailableException(serviceId, e);
        }
    }
}
