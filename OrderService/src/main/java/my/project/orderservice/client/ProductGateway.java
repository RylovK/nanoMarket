package my.project.orderservice.client;

import io.github.resilience4j.circuitbreaker.annotation.CircuitBreaker;
import io.github.resilience4j.retry.annotation.Retry;
import lombok.RequiredArgsConstructor;
import my.project.orderservice.dto.ProductAvailabilityDTO;
import my.project.orderservice.dto.ProductReservationRequest;
import my.project.orderservice.exception.ServiceUnavailableException;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.function.Supplier;

/**
 * Resilient access to the Product Service: wraps {@link ProductClient} with Resilience4j.
 * <p>
 * The annotations live on public methods of a separate bean on purpose: they work through a Spring AOP proxy,
 * so they are ignored on private methods and on calls from inside the same class.
 * Settings are in {@code order-service.yml} ({@code resilience4j.*}, instance "product-service").
 */
@Component
@RequiredArgsConstructor
public class ProductGateway {

    private static final String PRODUCT_SERVICE = "product-service";

    private final ProductClient productClient;

    @Retry(name = PRODUCT_SERVICE)
    @CircuitBreaker(name = PRODUCT_SERVICE)
    public ProductAvailabilityDTO getProductAvailability(Long productId) {
        return call(PRODUCT_SERVICE, () -> productClient.getProductAvailability(productId));
    }

    /**
     * Not retried: reservation is not idempotent, so a retry after a read timeout could reserve the stock twice.
     */
    @CircuitBreaker(name = PRODUCT_SERVICE)
    public void reserveProducts(List<ProductReservationRequest> reservationRequests) {
        call(PRODUCT_SERVICE, () -> {
            productClient.reserveProducts(reservationRequests);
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
