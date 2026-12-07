package my.project.cartservice.service.impl;

import my.project.cartservice.client.ProductGateway;
import my.project.cartservice.dto.CartUpdateRequest;
import my.project.cartservice.dto.ProductAvailabilityDTO;
import my.project.cartservice.entity.Cart;
import my.project.cartservice.exception.InsufficientStockException;
import my.project.cartservice.exception.ProductNotFoundException;
import my.project.cartservice.repository.CartRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.web.client.HttpClientErrorException;

import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class CartServiceImplTest {

    private static final long CART_ID = 10L;

    @Mock
    private CartRepository cartRepository;

    @Mock
    private ProductGateway productGateway;

    @InjectMocks
    private CartServiceImpl service;

    @Test
    void returnsEmptyCartWhenNoneIsStored() {
        when(cartRepository.findById(CART_ID)).thenReturn(Optional.empty());

        Cart cart = service.getCart(CART_ID);

        assertThat(cart.getId()).isEqualTo(CART_ID);
        assertThat(cart.getItems()).isEmpty();
    }

    @Test
    void setsQuantityOfProduct() {
        when(productGateway.getProductAvailability(1L)).thenReturn(new ProductAvailabilityDTO(1L, 5));
        when(cartRepository.findById(CART_ID)).thenReturn(Optional.of(cartWith(Map.of(1L, 1, 2L, 4))));

        service.updateCart(new CartUpdateRequest(CART_ID, 1L, 3));

        assertThat(savedCart().getItems()).containsExactlyInAnyOrderEntriesOf(Map.of(1L, 3, 2L, 4));
    }

    @Test
    void zeroQuantityRemovesProduct() {
        when(productGateway.getProductAvailability(1L)).thenReturn(new ProductAvailabilityDTO(1L, 5));
        when(cartRepository.findById(CART_ID)).thenReturn(Optional.of(cartWith(Map.of(1L, 1, 2L, 4))));

        service.updateCart(new CartUpdateRequest(CART_ID, 1L, 0));

        assertThat(savedCart().getItems()).containsExactly(Map.entry(2L, 4));
    }

    @Test
    void rejectsQuantityAboveStock() {
        when(productGateway.getProductAvailability(1L)).thenReturn(new ProductAvailabilityDTO(1L, 2));

        assertThatThrownBy(() -> service.updateCart(new CartUpdateRequest(CART_ID, 1L, 3)))
                .isInstanceOf(InsufficientStockException.class);

        verify(cartRepository, never()).save(any());
    }

    @Test
    void translatesNotFoundFromProductService() {
        when(productGateway.getProductAvailability(1L)).thenThrow(HttpClientErrorException.create(
                HttpStatus.NOT_FOUND, "Not Found", HttpHeaders.EMPTY, new byte[0], null));

        assertThatThrownBy(() -> service.updateCart(new CartUpdateRequest(CART_ID, 1L, 1)))
                .isInstanceOf(ProductNotFoundException.class);

        verify(cartRepository, never()).save(any());
    }

    private static Cart cartWith(Map<Long, Integer> items) {
        Cart cart = new Cart();
        cart.setId(CART_ID);
        cart.getItems().putAll(items);
        return cart;
    }

    private Cart savedCart() {
        ArgumentCaptor<Cart> captor = ArgumentCaptor.forClass(Cart.class);
        verify(cartRepository).save(captor.capture());
        return captor.getValue();
    }
}
