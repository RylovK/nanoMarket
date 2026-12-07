package my.project.orderservice;

import com.github.tomakehurst.wiremock.junit5.WireMockExtension;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import my.project.orderservice.repository.OrderRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

import org.assertj.core.api.InstanceOfAssertFactories;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;
import java.util.stream.Collectors;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * The checkout scenario of the Order Service: cart → stock check → reservation → order saved → cart cleared.
 * <p>
 * Postgres is real (Testcontainers), the Cart and Product services are stubbed by WireMock. The HTTP clients
 * go through the real stack: HTTP Service Clients, Spring Cloud LoadBalancer and Resilience4j.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class CheckoutIT {

    /** One stub server plays both the Product and the Cart Service (their paths do not overlap). */
    @RegisterExtension
    static WireMockExtension services = WireMockExtension.newInstance()
            .options(wireMockConfig().dynamicPort())
            .build();

    @DynamicPropertySource
    static void serviceInstances(DynamicPropertyRegistry registry) {
        // Eureka is off in the tests: LoadBalancer resolves the service ids through the simple discovery client
        registry.add("spring.cloud.discovery.client.simple.instances.product-service[0].uri", services::baseUrl);
        registry.add("spring.cloud.discovery.client.simple.instances.cart-service[0].uri", services::baseUrl);
    }

    @Autowired
    private MockMvcTester mvc;

    @Autowired
    private OrderRepository orderRepository;

    @Autowired
    private CircuitBreakerRegistry circuitBreakers;

    /** Every test uses its own customer (= cart id), so the orders of different tests do not mix. */
    private final long customerId = ThreadLocalRandom.current().nextLong(1, Long.MAX_VALUE);

    @BeforeEach
    void closeCircuitBreakers() {
        // the failure tests must not open a circuit breaker for the following tests
        circuitBreakers.getAllCircuitBreakers().forEach(CircuitBreaker::reset);
    }

    @Test
    void createsOrderReservesStockAndClearsCart() {
        stubCart(Map.of(1L, 2, 2L, 1));
        stubAvailability(1L, "100.00", 5);
        stubAvailability(2L, "50.50", 1);
        services.stubFor(post("/api/v1/stocks/reserve").willReturn(ok()));
        stubClearCart();

        MvcTestResult result = createOrder();

        assertThat(result).hasStatusOk();
        assertThat(result).bodyJson().extractingPath("$.status").isEqualTo("CREATED");
        assertThat(result).bodyJson().extractingPath("$.total").convertTo(InstanceOfAssertFactories.BIG_DECIMAL)
                .isEqualByComparingTo("250.50");
        assertThat(result).bodyJson().extractingPath("$.items").asArray().hasSize(2);

        services.verify(1, postRequestedFor(urlEqualTo("/api/v1/stocks/reserve"))
                .withRequestBody(equalToJson("""
                        [{"productId": 1, "quantity": 2}, {"productId": 2, "quantity": 1}]
                        """, true, false)));
        services.verify(1, deleteRequestedFor(urlEqualTo(cartPath())));
        assertThat(orderRepository.findByCustomerId(customerId)).hasSize(1);
    }

    @Test
    void rejectsEmptyCart() {
        stubCart(Map.of());

        assertThat(createOrder()).hasStatus(HttpStatus.UNPROCESSABLE_CONTENT);

        services.verify(0, postRequestedFor(urlEqualTo("/api/v1/stocks/reserve")));
        assertThat(orderRepository.findByCustomerId(customerId)).isEmpty();
    }

    @Test
    void rejectsOrderWhenStockIsInsufficient() {
        stubCart(Map.of(1L, 3));
        stubAvailability(1L, "100.00", 2);

        assertThat(createOrder()).hasStatus(HttpStatus.CONFLICT);

        services.verify(0, postRequestedFor(urlEqualTo("/api/v1/stocks/reserve")));
        services.verify(0, deleteRequestedFor(urlEqualTo(cartPath())));
        assertThat(orderRepository.findByCustomerId(customerId)).isEmpty();
    }

    @Test
    void rejectsOrderWhenStockWasTakenByAnotherOrder() {
        // the check passed, but another order took the stock before the reservation: Product Service answers 409
        stubCart(Map.of(1L, 2));
        stubAvailability(1L, "100.00", 5);
        services.stubFor(post("/api/v1/stocks/reserve").willReturn(aResponse()
                .withStatus(409)
                .withHeader("Content-Type", "application/problem+json")
                .withBody("""
                        {"status": 409, "title": "Conflict", "detail": "Not enough stock for product 1"}
                        """)));

        MvcTestResult result = createOrder();

        assertThat(result).hasStatus(HttpStatus.CONFLICT);
        assertThat(result).bodyJson().extractingPath("$.detail").asString()
                .contains("Not enough stock for product 1");
        services.verify(0, deleteRequestedFor(urlEqualTo(cartPath())));
        assertThat(orderRepository.findByCustomerId(customerId)).isEmpty();
    }

    @Test
    void retriesAvailabilityCheckOnServerErrors() {
        stubCart(Map.of(1L, 1));
        services.stubFor(get("/api/v1/stocks/availability/1").willReturn(serviceUnavailable()));

        assertThat(createOrder()).hasStatus(HttpStatus.BAD_GATEWAY);

        // resilience4j.retry maxAttempts = 3: the read is idempotent, so it is retried
        services.verify(3, getRequestedFor(urlEqualTo("/api/v1/stocks/availability/1")));
        services.verify(0, postRequestedFor(urlEqualTo("/api/v1/stocks/reserve")));
    }

    @Test
    void doesNotRetryReservation() {
        stubCart(Map.of(1L, 1));
        stubAvailability(1L, "100.00", 5);
        services.stubFor(post("/api/v1/stocks/reserve").willReturn(serverError()));

        assertThat(createOrder()).hasStatus(HttpStatus.BAD_GATEWAY);

        // reservation is not idempotent: a retry could reserve the stock twice
        services.verify(1, postRequestedFor(urlEqualTo("/api/v1/stocks/reserve")));
        services.verify(0, deleteRequestedFor(urlEqualTo(cartPath())));
        assertThat(orderRepository.findByCustomerId(customerId)).isEmpty();
    }

    private MvcTestResult createOrder() {
        return mvc.post().uri("/api/v1/orders")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"customerId": %d}
                        """.formatted(customerId))
                .exchange();
    }

    private String cartPath() {
        return "/api/v1/carts/" + customerId;
    }

    private void stubCart(Map<Long, Integer> items) {
        String itemsJson = items.entrySet().stream()
                .map(item -> "\"%d\": %d".formatted(item.getKey(), item.getValue()))
                .collect(Collectors.joining(", "));
        services.stubFor(get(cartPath()).willReturn(okJson("""
                {"id": %d, "items": {%s}, "lastUpdated": "2026-01-01T10:00:00"}
                """.formatted(customerId, itemsJson))));
    }

    private void stubClearCart() {
        services.stubFor(delete(cartPath()).willReturn(ok()));
    }

    private void stubAvailability(long productId, String price, int quantity) {
        services.stubFor(get("/api/v1/stocks/availability/" + productId).willReturn(okJson("""
                {"id": %d, "price": %s, "quantity": %d}
                """.formatted(productId, price, quantity))));
    }
}
