package my.project.orderservice.service;

import jakarta.validation.Valid;
import my.project.orderservice.dto.OrderDTO;
import my.project.orderservice.entity.OrderEntity;

import java.util.List;
import java.util.UUID;

/**
 * Creates and reads orders. Status changes go through {@link OrderSagaService}: they involve the other services.
 */
public interface OrderService {

    /**
     * Creates a new order.
     *
     * @param orderEntity the {@link OrderEntity} object containing the details of the order to be created
     * @return the created {@link OrderDTO} object representing the order
     */
    OrderDTO createOrder(@Valid OrderEntity orderEntity);

    /**
     * Retrieves an order by its unique identifier.
     *
     * @param orderId the unique identifier of the order to retrieve
     * @return the {@link OrderDTO} object representing the order with the given ID
     */
    OrderDTO getOrderById(UUID orderId);

    /**
     * Retrieves a list of orders for a specific customer.
     *
     * @param userId the unique identifier of the customer whose orders to retrieve
     * @return a list of {@link OrderDTO} objects representing the orders placed by the given customer
     */
    List<OrderDTO> getOrdersByCustomerId(Long userId);
}
