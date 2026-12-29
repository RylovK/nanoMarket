package my.project.orderservice.service;

import my.project.orderservice.dto.OrderDTO;
import my.project.orderservice.dto.OrderRequest;

/**
 * Service interface for the checkout: turns the customer's cart into an order.
 */
public interface CheckoutService {

    /**
     * Saves a {@code PENDING} order for the customer's cart and starts the saga, which reserves the stock
     * and confirms or cancels the order asynchronously.
     *
     * @param orderRequest the {@link OrderRequest} object containing the customer details
     * @return the created {@link OrderDTO} object representing the order
     */
    OrderDTO placeOrder(OrderRequest orderRequest);
}
