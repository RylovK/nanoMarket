package my.project.orderservice.service.impl;

import my.project.orderservice.client.CartGateway;
import my.project.orderservice.client.ProductGateway;
import my.project.orderservice.dto.Cart;
import my.project.orderservice.dto.OrderRequest;
import my.project.orderservice.dto.ProductAvailabilityDTO;
import my.project.orderservice.dto.ProductReservationRequest;
import my.project.orderservice.entity.OrderEntity;
import my.project.orderservice.entity.OrderItem;
import my.project.orderservice.exception.EmptyCartException;
import my.project.orderservice.exception.InsufficientStockException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.client.HttpClientErrorException;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class ProductReservationServiceImplTest {

    private static final long CUSTOMER_ID = 7L;

    @Mock
    private ProductGateway productGateway;

    @Mock
    private CartGateway cartGateway;

    @InjectMocks
    private ProductReservationServiceImpl service;

    @Test
    void buildsOrderFromCartReservesStockAndClearsCart() {
        givenCart(Map.of(1L, 2, 2L, 1));
        when(productGateway.getProductAvailability(1L)).thenReturn(availability(1L, "10.00", 5));
        when(productGateway.getProductAvailability(2L)).thenReturn(availability(2L, "2.50", 1));

        OrderEntity order = service.checkStockAndReserveProducts(new OrderRequest(CUSTOMER_ID));

        assertThat(order.getCustomerId()).isEqualTo(CUSTOMER_ID);
        assertThat(order.getTotal()).isEqualByComparingTo("22.50");
        assertThat(order.getItems())
                .extracting(OrderItem::getProductId, OrderItem::getQuantity, OrderItem::getOrder)
                .containsExactlyInAnyOrder(
                        tuple(1L, 2, order),
                        tuple(2L, 1, order));
        verify(productGateway).reserveProducts(argThat(requests -> requests.size() == 2 && requests.containsAll(List.of(
                new ProductReservationRequest(1L, 2), new ProductReservationRequest(2L, 1)))));
        verify(cartGateway).clearCart(CUSTOMER_ID);
    }

    @Test
    void rejectsEmptyCart() {
        givenCart(Map.of());

        assertThatThrownBy(() -> service.checkStockAndReserveProducts(new OrderRequest(CUSTOMER_ID)))
                .isInstanceOf(EmptyCartException.class);

        verifyNoInteractions(productGateway);
        verify(cartGateway, never()).clearCart(any());
    }

    @Test
    void rejectsOrderBeforeReservationWhenStockIsInsufficient() {
        givenCart(Map.of(1L, 3));
        when(productGateway.getProductAvailability(1L)).thenReturn(availability(1L, "10.00", 2));

        assertThatThrownBy(() -> service.checkStockAndReserveProducts(new OrderRequest(CUSTOMER_ID)))
                .isInstanceOf(InsufficientStockException.class)
                .hasMessageContaining("requested 3, available 2");

        verify(productGateway, never()).reserveProducts(any());
        verify(cartGateway, never()).clearCart(any());
    }

    @Test
    void translatesReservationConflictAndKeepsCart() {
        givenCart(Map.of(1L, 1));
        when(productGateway.getProductAvailability(1L)).thenReturn(availability(1L, "10.00", 1));
        HttpClientErrorException conflict = HttpClientErrorException.create(
                HttpStatus.CONFLICT, "Conflict", HttpHeaders.EMPTY, new byte[0], null);
        // in production RestClient sets the converter that reads the ProblemDetail body
        conflict.setBodyConvertFunction(type ->
                ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, "Not enough stock for product 1"));
        doThrow(conflict).when(productGateway).reserveProducts(any());

        assertThatThrownBy(() -> service.checkStockAndReserveProducts(new OrderRequest(CUSTOMER_ID)))
                .isInstanceOf(InsufficientStockException.class)
                .hasMessage("Not enough stock for product 1");

        verify(cartGateway, never()).clearCart(any());
    }

    private void givenCart(Map<Long, Integer> items) {
        when(cartGateway.getCart(CUSTOMER_ID))
                .thenReturn(new Cart(CUSTOMER_ID, new LinkedHashMap<>(items), LocalDateTime.now()));
    }

    private static ProductAvailabilityDTO availability(long productId, String price, int quantity) {
        return new ProductAvailabilityDTO(productId, new BigDecimal(price), quantity);
    }
}
