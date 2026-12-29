package my.project.orderservice.service.impl;

import my.project.orderservice.client.CartGateway;
import my.project.orderservice.client.ProductGateway;
import my.project.orderservice.dto.Cart;
import my.project.orderservice.dto.OrderRequest;
import my.project.orderservice.dto.ProductAvailabilityDTO;
import my.project.orderservice.entity.OrderEntity;
import my.project.orderservice.entity.OrderItem;
import my.project.orderservice.exception.EmptyCartException;
import my.project.orderservice.exception.InsufficientStockException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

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
    void buildsPendingOrderFromCart() {
        givenCart(Map.of(1L, 2, 2L, 1));
        when(productGateway.getProductAvailability(1L)).thenReturn(availability(1L, "10.00", 5));
        when(productGateway.getProductAvailability(2L)).thenReturn(availability(2L, "2.50", 1));

        OrderEntity order = service.buildPendingOrder(new OrderRequest(CUSTOMER_ID));

        assertThat(order.getCustomerId()).isEqualTo(CUSTOMER_ID);
        assertThat(order.getStatus()).isEqualTo(OrderEntity.Status.PENDING);
        assertThat(order.getTotal()).isEqualByComparingTo("22.50");
        assertThat(order.getItems())
                .extracting(OrderItem::getProductId, OrderItem::getQuantity, OrderItem::getOrder)
                .containsExactlyInAnyOrder(
                        tuple(1L, 2, order),
                        tuple(2L, 1, order));
    }

    @Test
    void rejectsEmptyCart() {
        givenCart(Map.of());

        assertThatThrownBy(() -> service.buildPendingOrder(new OrderRequest(CUSTOMER_ID)))
                .isInstanceOf(EmptyCartException.class);

        verifyNoInteractions(productGateway);
    }

    @Test
    void rejectsOrderWhenStockIsInsufficient() {
        givenCart(Map.of(1L, 3));
        when(productGateway.getProductAvailability(1L)).thenReturn(availability(1L, "10.00", 2));

        assertThatThrownBy(() -> service.buildPendingOrder(new OrderRequest(CUSTOMER_ID)))
                .isInstanceOf(InsufficientStockException.class)
                .hasMessageContaining("requested 3, available 2");
    }

    private void givenCart(Map<Long, Integer> items) {
        when(cartGateway.getCart(CUSTOMER_ID))
                .thenReturn(new Cart(CUSTOMER_ID, new LinkedHashMap<>(items), LocalDateTime.now()));
    }

    private static ProductAvailabilityDTO availability(long productId, String price, int quantity) {
        return new ProductAvailabilityDTO(productId, new BigDecimal(price), quantity);
    }
}
