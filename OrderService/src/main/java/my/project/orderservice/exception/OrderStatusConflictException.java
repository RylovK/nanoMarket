package my.project.orderservice.exception;

import my.project.orderservice.entity.OrderEntity;

import java.util.UUID;

/**
 * The order cannot move from its current status to the requested one (409).
 */
public class OrderStatusConflictException extends RuntimeException {

    public OrderStatusConflictException(UUID orderId, OrderEntity.Status current, OrderEntity.Status requested) {
        super("Order %s is %s and cannot become %s".formatted(orderId, current, requested));
    }
}
