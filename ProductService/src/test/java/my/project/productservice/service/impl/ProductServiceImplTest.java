package my.project.productservice.service.impl;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import my.project.events.StockItem;
import my.project.productservice.exception.EntityNotFoundException;
import my.project.productservice.exception.OutOfStockException;
import my.project.productservice.mapper.ProductMapper;
import my.project.productservice.repository.BrandRepository;
import my.project.productservice.repository.CategoryRepository;
import my.project.productservice.repository.ProductRepository;
import my.project.productservice.validator.ProductValidator;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class ProductServiceImplTest {

    @Mock
    private ProductRepository productRepository;
    @Mock
    private BrandRepository brandRepository;
    @Mock
    private CategoryRepository categoryRepository;
    @Mock
    private ProductMapper productMapper;
    @Mock
    private ProductValidator productValidator;

    private final MeterRegistry meterRegistry = new SimpleMeterRegistry();

    private ProductServiceImpl service;

    @BeforeEach
    void createService() {
        service = new ProductServiceImpl(productRepository, brandRepository, categoryRepository, productMapper,
                productValidator, meterRegistry);
    }

    @Test
    void failureCountersAreExportedBeforeTheFirstFailure() {
        assertThat(meterRegistry.find("stock.reservation.failed").counters())
                .extracting(counter -> counter.getId().getTag("reason"), Counter::count)
                .containsExactlyInAnyOrder(tuple("out_of_stock", 0.0), tuple("not_found", 0.0));
    }

    @Test
    void reservesProductsInIdOrder() {
        when(productRepository.decreaseStock(anyLong(), anyInt())).thenReturn(1);

        service.reserveProducts(List.of(
                new StockItem(3L, 1),
                new StockItem(1L, 2),
                new StockItem(2L, 3)));

        // a fixed lock order prevents deadlocks between concurrent orders
        InOrder inOrder = inOrder(productRepository);
        inOrder.verify(productRepository).decreaseStock(1L, 2);
        inOrder.verify(productRepository).decreaseStock(2L, 3);
        inOrder.verify(productRepository).decreaseStock(3L, 1);
        assertThat(failedReservations()).isZero();
    }

    @Test
    void notEnoughStockIsOutOfStock() {
        when(productRepository.decreaseStock(1L, 5)).thenReturn(0);
        when(productRepository.existsById(1L)).thenReturn(true);

        assertThatThrownBy(() -> service.reserveProducts(List.of(new StockItem(1L, 5))))
                .isInstanceOf(OutOfStockException.class);
        assertThat(failedReservations("out_of_stock")).isEqualTo(1);
        assertThat(failedReservations()).isEqualTo(1);
    }

    @Test
    void missingProductIsNotFound() {
        when(productRepository.decreaseStock(1L, 5)).thenReturn(0);
        when(productRepository.existsById(1L)).thenReturn(false);

        assertThatThrownBy(() -> service.reserveProducts(List.of(new StockItem(1L, 5))))
                .isInstanceOf(EntityNotFoundException.class)
                .hasMessage("Product 1 not found");
        assertThat(failedReservations("not_found")).isEqualTo(1);
        assertThat(failedReservations()).isEqualTo(1);
    }

    @Test
    void stopsAtFirstFailedProduct() {
        when(productRepository.decreaseStock(1L, 1)).thenReturn(0);
        when(productRepository.existsById(1L)).thenReturn(true);

        assertThatThrownBy(() -> service.reserveProducts(List.of(
                new StockItem(2L, 1), new StockItem(1L, 1))))
                .isInstanceOf(OutOfStockException.class);

        // product 2 is not touched; already decreased products are rolled back by the transaction (see StockReservationIT)
        verify(productRepository, never()).decreaseStock(2L, 1);
        assertThat(failedReservations("out_of_stock")).isEqualTo(1);
        assertThat(failedReservations()).isEqualTo(1);
    }

    @Test
    void releasesProductsInIdOrder() {
        when(productRepository.increaseStock(anyLong(), anyInt())).thenReturn(1);

        service.releaseProducts(List.of(
                new StockItem(3L, 1),
                new StockItem(1L, 2),
                new StockItem(2L, 3)));

        // the same lock order as in the reservation
        InOrder inOrder = inOrder(productRepository);
        inOrder.verify(productRepository).increaseStock(1L, 2);
        inOrder.verify(productRepository).increaseStock(2L, 3);
        inOrder.verify(productRepository).increaseStock(3L, 1);
        verifyNoMoreInteractions(productRepository);
    }

    @Test
    void missingProductDoesNotBlockTheReleaseOfOthers() {
        when(productRepository.increaseStock(1L, 1)).thenReturn(0);
        when(productRepository.increaseStock(2L, 4)).thenReturn(1);

        service.releaseProducts(List.of(
                new StockItem(1L, 1), new StockItem(2L, 4)));

        verify(productRepository).increaseStock(2L, 4);
    }

    @Test
    void availabilityOfMissingProductIsNotFound() {
        when(productRepository.findAvailabilityById(1L)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.getProductAvailability(1L))
                .isInstanceOf(EntityNotFoundException.class);
    }

    private double failedReservations(String reason) {
        return meterRegistry.counter("stock.reservation.failed", "reason", reason).count();
    }

    /** Failures with any reason. */
    private double failedReservations() {
        return meterRegistry.find("stock.reservation.failed").counters().stream().mapToDouble(Counter::count).sum();
    }
}
