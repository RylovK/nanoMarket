package my.project.orderservice.exception;

import jakarta.persistence.EntityNotFoundException;

import java.util.UUID;

public class OrderNotFoundException extends EntityNotFoundException {

    public OrderNotFoundException(UUID orderId) {
        super("Order not found: " + orderId);
    }
}
