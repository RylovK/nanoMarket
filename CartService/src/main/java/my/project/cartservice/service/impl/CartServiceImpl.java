package my.project.cartservice.service.impl;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import my.project.cartservice.client.ProductGateway;
import my.project.cartservice.dto.CartUpdateRequest;
import my.project.cartservice.dto.ProductAvailabilityDTO;
import my.project.cartservice.entity.Cart;
import my.project.cartservice.exception.InsufficientStockException;
import my.project.cartservice.exception.ProductNotFoundException;
import my.project.cartservice.repository.CartRepository;
import my.project.cartservice.service.CartService;
import org.springframework.stereotype.Service;
import org.springframework.web.client.HttpClientErrorException;

import java.time.LocalDateTime;

@Service
@RequiredArgsConstructor
@Slf4j
public class CartServiceImpl implements CartService {

    private final CartRepository cartRepository;
    private final ProductGateway productGateway;

    public Cart getCart(Long cartId) {
        log.info("Getting cart with id: {}", cartId);
        return cartRepository.findById(cartId).orElseGet(() -> {
            Cart cart = new Cart();
            cart.setId(cartId);
            return cart;
        });
    }

    public void updateCart(CartUpdateRequest request) {
        Long productId = request.productId();
        ProductAvailabilityDTO product = getProductAvailability(productId);

        if (request.quantity() > product.quantity()) {
            log.warn("Requested quantity {} of product {} is greater than stock {}", request.quantity(), productId, product.quantity());
            throw new InsufficientStockException(productId, request.quantity(), product.quantity());
        }

        Cart cart = getCart(request.cartId());

        if (request.quantity() > 0) {
            cart.getItems().put(productId, request.quantity());
        } else {
            cart.getItems().remove(productId);
        }

        cart.setLastUpdated(LocalDateTime.now());
        log.info("Updating cart {}", cart);
        cartRepository.save(cart);
    }

    private ProductAvailabilityDTO getProductAvailability(Long productId) {
        try {
            return productGateway.getProductAvailability(productId);
        } catch (HttpClientErrorException.NotFound e) {
            throw new ProductNotFoundException(productId);
        }
    }

    public void clearCart(Long cartId) {
        log.info("Clearing cart {}", cartId);
        cartRepository.deleteById(cartId);
    }
}
