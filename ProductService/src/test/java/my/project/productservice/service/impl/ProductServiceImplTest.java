package my.project.productservice.service.impl;

import my.project.productservice.dto.ProductReservationRequest;
import my.project.productservice.exception.EntityNotFoundException;
import my.project.productservice.exception.OutOfStockException;
import my.project.productservice.mapper.ProductMapper;
import my.project.productservice.repository.BrandRepository;
import my.project.productservice.repository.CategoryRepository;
import my.project.productservice.repository.ProductRepository;
import my.project.productservice.validator.ProductValidator;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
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

    @InjectMocks
    private ProductServiceImpl service;

    @Test
    void reservesProductsInIdOrder() {
        when(productRepository.decreaseStock(anyLong(), anyInt())).thenReturn(1);

        service.reserveProducts(List.of(
                new ProductReservationRequest(3L, 1),
                new ProductReservationRequest(1L, 2),
                new ProductReservationRequest(2L, 3)));

        // a fixed lock order prevents deadlocks between concurrent orders
        InOrder inOrder = inOrder(productRepository);
        inOrder.verify(productRepository).decreaseStock(1L, 2);
        inOrder.verify(productRepository).decreaseStock(2L, 3);
        inOrder.verify(productRepository).decreaseStock(3L, 1);
    }

    @Test
    void notEnoughStockIsOutOfStock() {
        when(productRepository.decreaseStock(1L, 5)).thenReturn(0);
        when(productRepository.existsById(1L)).thenReturn(true);

        assertThatThrownBy(() -> service.reserveProducts(List.of(new ProductReservationRequest(1L, 5))))
                .isInstanceOf(OutOfStockException.class);
    }

    @Test
    void missingProductIsNotFound() {
        when(productRepository.decreaseStock(1L, 5)).thenReturn(0);
        when(productRepository.existsById(1L)).thenReturn(false);

        assertThatThrownBy(() -> service.reserveProducts(List.of(new ProductReservationRequest(1L, 5))))
                .isInstanceOf(EntityNotFoundException.class)
                .hasMessage("Product 1 not found");
    }

    @Test
    void stopsAtFirstFailedProduct() {
        when(productRepository.decreaseStock(1L, 1)).thenReturn(0);
        when(productRepository.existsById(1L)).thenReturn(true);

        assertThatThrownBy(() -> service.reserveProducts(List.of(
                new ProductReservationRequest(2L, 1), new ProductReservationRequest(1L, 1))))
                .isInstanceOf(OutOfStockException.class);

        // product 2 is not touched; already decreased products are rolled back by the transaction (see StockReservationIT)
        verify(productRepository, never()).decreaseStock(2L, 1);
    }

    @Test
    void availabilityOfMissingProductIsNotFound() {
        when(productRepository.findAvailabilityById(1L)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.getProductAvailability(1L))
                .isInstanceOf(EntityNotFoundException.class);
    }
}
