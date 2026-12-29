package my.project.orderservice.service;

import my.project.orderservice.dto.OrderRequest;
import my.project.orderservice.entity.OrderEntity;

/**
 * Prepares an order for the checkout: the customer's cart with the current prices and a preliminary stock check.
 * The stock is reserved later, by the order saga.
 */
public interface ProductReservationService {

    /**
     * Builds a new, not yet saved order from the customer's cart.
     *
     * @param orderRequest the {@link OrderRequest} object containing the customer details
     * @return a {@code PENDING} {@link OrderEntity} with items, current prices and the total
     * @throws my.project.orderservice.exception.EmptyCartException         if the cart is empty
     * @throws my.project.orderservice.exception.InsufficientStockException if there is obviously not enough stock
     */
    OrderEntity buildPendingOrder(OrderRequest orderRequest);
}
