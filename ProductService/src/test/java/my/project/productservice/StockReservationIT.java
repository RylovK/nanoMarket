package my.project.productservice;

import io.micrometer.core.instrument.MeterRegistry;
import my.project.productservice.dto.ProductReservationRequest;
import my.project.productservice.exception.EntityNotFoundException;
import my.project.productservice.exception.OutOfStockException;
import my.project.productservice.repository.ProductRepository;
import my.project.productservice.service.ProductService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.micrometer.metrics.test.autoconfigure.AutoConfigureMetrics;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.IntFunction;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Stock reservation on a real Postgres: no overselling under concurrent orders, all-or-nothing reservation
 * of several products, no deadlocks between orders that list the same products in a different order.
 */
@SpringBootTest
@AutoConfigureMetrics(export = false) // an in-memory registry: @SpringBootTest records no metrics by default
@Import({TestcontainersConfiguration.class, TestData.class})
class StockReservationIT {

    @Autowired
    private ProductService productService;

    @Autowired
    private ProductRepository productRepository;

    @Autowired
    private TestData testData;

    @Autowired
    private MeterRegistry meterRegistry;

    @Test
    void concurrentOrdersNeverOversell() throws Exception {
        long productId = testData.product(10);
        double failedBefore = failedReservations("out_of_stock");

        // 50 buyers want 1 item each at the same moment, but only 10 items are in stock
        List<Boolean> results = runConcurrently(50, buyer -> () -> {
            try {
                productService.reserveProducts(List.of(new ProductReservationRequest(productId, 1)));
                return true;
            } catch (OutOfStockException e) {
                return false;
            }
        });

        assertThat(results).filteredOn(reserved -> reserved).hasSize(10);
        assertThat(stock(productId)).isZero();
        assertThat(failedReservations("out_of_stock") - failedBefore).isEqualTo(40.0);
    }

    @Test
    void failedReservationRollsBackTheWholeOrder() {
        long first = testData.product(5);
        long second = testData.product(1);

        // the first product is decreased, then the second one fails: the transaction is rolled back
        assertThatThrownBy(() -> productService.reserveProducts(List.of(
                new ProductReservationRequest(first, 2),
                new ProductReservationRequest(second, 3))))
                .isInstanceOf(OutOfStockException.class);

        assertThat(stock(first)).isEqualTo(5);
        assertThat(stock(second)).isEqualTo(1);
    }

    @Test
    void ordersWithTheSameProductsInDifferentOrderDoNotDeadlock() throws Exception {
        long a = testData.product(100);
        long b = testData.product(100);

        // half of the orders list (a, b), the other half (b, a). Without a fixed lock order two such
        // transactions can wait for each other's row lock, and Postgres aborts one with "deadlock detected".
        List<Boolean> results = runConcurrently(40, order -> () -> {
            List<ProductReservationRequest> items = order % 2 == 0
                    ? List.of(new ProductReservationRequest(a, 1), new ProductReservationRequest(b, 1))
                    : List.of(new ProductReservationRequest(b, 1), new ProductReservationRequest(a, 1));
            productService.reserveProducts(items);
            return true;
        });

        assertThat(results).hasSize(40).containsOnly(true);
        assertThat(stock(a)).isEqualTo(60);
        assertThat(stock(b)).isEqualTo(60);
    }

    @Test
    void unknownProductIsNotFoundRatherThanOutOfStock() {
        double failedBefore = failedReservations("not_found");

        assertThatThrownBy(() -> productService.reserveProducts(List.of(new ProductReservationRequest(-1L, 1))))
                .isInstanceOf(EntityNotFoundException.class)
                .hasMessage("Product -1 not found");

        assertThat(failedReservations("not_found") - failedBefore).isEqualTo(1.0);
    }

    private int stock(long productId) {
        return productRepository.findById(productId).orElseThrow().getQuantity();
    }

    /** The counter lives as long as the shared context: tests compare its values before and after. */
    private double failedReservations(String reason) {
        return meterRegistry.counter("stock.reservation.failed", "reason", reason).count();
    }

    /** Starts all tasks at the same moment (a latch), waits for them and returns their results. */
    private static <T> List<T> runConcurrently(int tasks, IntFunction<Callable<T>> task)
            throws Exception {
        CountDownLatch start = new CountDownLatch(1);
        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<T>> futures = new ArrayList<>();
            for (int i = 0; i < tasks; i++) {
                Callable<T> callable = task.apply(i);
                futures.add(executor.submit(() -> {
                    start.await();
                    return callable.call();
                }));
            }
            start.countDown();
            List<T> results = new ArrayList<>();
            for (Future<T> future : futures) {
                results.add(future.get());
            }
            return results;
        }
    }
}
