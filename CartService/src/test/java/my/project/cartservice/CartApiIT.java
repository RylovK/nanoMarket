package my.project.cartservice;

import com.github.tomakehurst.wiremock.junit5.WireMockExtension;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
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

import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * Cart API on a real Redis (Testcontainers); the Product Service is stubbed by WireMock and called through
 * the real HTTP Service Client, Spring Cloud LoadBalancer and Resilience4j.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class CartApiIT {

    @RegisterExtension
    static WireMockExtension productService = WireMockExtension.newInstance()
            .options(wireMockConfig().dynamicPort())
            .build();

    @DynamicPropertySource
    static void serviceInstances(DynamicPropertyRegistry registry) {
        // Eureka is off in the tests: LoadBalancer resolves the service id through the simple discovery client
        registry.add("spring.cloud.discovery.client.simple.instances.product-service[0].uri", productService::baseUrl);
    }

    @Autowired
    private MockMvcTester mvc;

    @Autowired
    private CircuitBreakerRegistry circuitBreakers;

    /** Every test works with its own cart. */
    private final long cartId = ThreadLocalRandom.current().nextLong(1, Long.MAX_VALUE);

    @BeforeEach
    void closeCircuitBreakers() {
        circuitBreakers.getAllCircuitBreakers().forEach(CircuitBreaker::reset);
    }

    @Test
    void unknownCartIsEmpty() {
        MvcTestResult result = mvc.get().uri("/api/v1/carts/{id}", cartId).exchange();

        assertThat(result).hasStatusOk();
        assertThat(result).bodyJson().extractingPath("$.items").asMap().isEmpty();
    }

    @Test
    void putsProductIntoCartAndChangesQuantity() {
        stubAvailability(1L, 5);

        assertThat(updateCart(1L, 2)).hasStatusOk();
        assertThat(updateCart(1L, 3)).hasStatusOk();

        assertThat(getCart()).bodyJson().extractingPath("$.items").isEqualTo(Map.of("1", 3));
    }

    @Test
    void zeroQuantityRemovesProduct() {
        stubAvailability(1L, 5);
        stubAvailability(2L, 5);
        updateCart(1L, 1);
        updateCart(2L, 1);

        assertThat(updateCart(1L, 0)).hasStatusOk();

        assertThat(getCart()).bodyJson().extractingPath("$.items").isEqualTo(Map.of("2", 1));
    }

    @Test
    void rejectsQuantityAboveStock() {
        stubAvailability(1L, 2);

        MvcTestResult result = updateCart(1L, 3);

        assertThat(result).hasStatus(HttpStatus.CONFLICT);
        assertThat(result).bodyJson().extractingPath("$.detail").asString().contains("requested 3, available 2");
        assertThat(getCart()).bodyJson().extractingPath("$.items").asMap().isEmpty();
    }

    @Test
    void rejectsUnknownProduct() {
        productService.stubFor(get("/api/v1/stocks/availability/404").willReturn(notFound()));

        assertThat(updateCart(404L, 1)).hasStatus(HttpStatus.NOT_FOUND);
    }

    @Test
    void validatesRequest() {
        MvcTestResult result = mvc.post().uri("/api/v1/carts/update")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"productId": 1, "quantity": -1}
                        """)
                .exchange();

        assertThat(result).hasStatus(HttpStatus.BAD_REQUEST);
        assertThat(result).bodyJson().extractingPath("$.errors").asMap()
                .containsOnlyKeys("cartId", "quantity");
        productService.verify(0, anyRequestedFor(anyUrl()));
    }

    @Test
    void answersBadGatewayWhenProductServiceFails() {
        productService.stubFor(get("/api/v1/stocks/availability/1").willReturn(serverError()));

        assertThat(updateCart(1L, 1)).hasStatus(HttpStatus.BAD_GATEWAY);

        // resilience4j.retry maxAttempts = 3, and no other retry layer below it
        productService.verify(3, getRequestedFor(urlEqualTo("/api/v1/stocks/availability/1")));
    }

    @Test
    void clearsCart() {
        stubAvailability(1L, 5);
        updateCart(1L, 1);

        assertThat(mvc.delete().uri("/api/v1/carts/{id}", cartId)).hasStatusOk();

        assertThat(getCart()).bodyJson().extractingPath("$.items").asMap().isEmpty();
    }

    private MvcTestResult updateCart(long productId, int quantity) {
        return mvc.post().uri("/api/v1/carts/update")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"cartId": %d, "productId": %d, "quantity": %d}
                        """.formatted(cartId, productId, quantity))
                .exchange();
    }

    private MvcTestResult getCart() {
        return mvc.get().uri("/api/v1/carts/{id}", cartId).exchange();
    }

    private void stubAvailability(long productId, int quantity) {
        productService.stubFor(get("/api/v1/stocks/availability/" + productId).willReturn(okJson("""
                {"id": %d, "quantity": %d}
                """.formatted(productId, quantity))));
    }
}
