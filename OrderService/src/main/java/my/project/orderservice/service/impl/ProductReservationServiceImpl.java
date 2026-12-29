package my.project.orderservice.service.impl;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import my.project.orderservice.client.CartGateway;
import my.project.orderservice.client.ProductGateway;
import my.project.orderservice.dto.Cart;
import my.project.orderservice.dto.OrderRequest;
import my.project.orderservice.entity.OrderEntity;
import my.project.orderservice.entity.OrderItem;
import my.project.orderservice.exception.EmptyCartException;
import my.project.orderservice.exception.InsufficientStockException;
import my.project.orderservice.service.ProductReservationService;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.util.Map;

/**
 * Builds an order from the customer's cart. The stock check here only rejects hopeless orders early:
 * another order may still take the stock, the reservation in the Product Service decides.
 * <p>
 * Failures are not hidden behind fallbacks: the caller gets an error and no order is created.
 * Resilience (retries, circuit breakers) is applied by {@link ProductGateway} and {@link CartGateway}.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class ProductReservationServiceImpl implements ProductReservationService {

    private final ProductGateway productGateway;
    private final CartGateway cartGateway;

    @Override
    public OrderEntity buildPendingOrder(OrderRequest orderRequest) {
        var customerId = orderRequest.customerId();
        var orderEntity = new OrderEntity(customerId);
        var cart = validateAndGetCart(customerId);

        cart.items().entrySet().forEach(item -> checkStockAndAddToOrder(item, orderEntity));
        return orderEntity;
    }

    /**
     * Validates the stock availability for a cart item and adds it to the order.
     *
     * @param cartItem    the cart item containing the product ID and quantity
     * @param orderEntity the order to which the item should be added
     * @throws InsufficientStockException if there is insufficient stock
     */
    private void checkStockAndAddToOrder(Map.Entry<Long, Integer> cartItem, OrderEntity orderEntity) {
        Long productId = cartItem.getKey();
        Integer quantityToOrder = cartItem.getValue();
        Long customerId = orderEntity.getCustomerId();
        log.debug("Getting availability of product {} for customer {}", productId, customerId);
        var availability = productGateway.getProductAvailability(productId);

        if (availability.quantity() < quantityToOrder) {
            log.warn("Not enough stock for product {} for customer {}", productId, customerId);
            throw new InsufficientStockException(productId, quantityToOrder, availability.quantity());
        }
        OrderItem item = new OrderItem();
        item.setProductId(productId);
        item.setQuantity(quantityToOrder);
        item.setPrice(availability.price());
        orderEntity.getItems().add(item);
        item.setOrder(orderEntity);

        BigDecimal total = orderEntity.getTotal().add(availability.price().multiply(BigDecimal.valueOf(quantityToOrder)));
        orderEntity.setTotal(total);

        log.debug("Product {} with quantity {} added to order for customer {}", productId, quantityToOrder, customerId);
    }

    /**
     * Retrieves the cart for the specified customer and validates that it is not empty.
     *
     * @param customerId the ID of the customer whose cart needs to be validated
     * @return a {@link Cart} containing the items for the specified customer
     * @throws EmptyCartException if the cart is empty or not found
     */
    private Cart validateAndGetCart(Long customerId) {
        log.debug("Retrieving cart for customer with ID: {}", customerId);
        Cart cart = cartGateway.getCart(customerId);
        if (cart.items().isEmpty()) {
            log.warn("Cart is empty or not found for customer with ID: {}", customerId);
            throw new EmptyCartException(customerId);
        }
        log.debug("Cart retrieved successfully for customer with ID: {}", customerId);
        return cart;
    }
}
