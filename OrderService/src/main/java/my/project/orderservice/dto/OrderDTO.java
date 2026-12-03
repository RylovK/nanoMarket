package my.project.orderservice.dto;

import my.project.orderservice.entity.OrderEntity;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

/**
 * Data transfer object (DTO) representing an order.
 * Contains details about the order, including customer information, total amount,
 * order status, and the list of order items.
 */
public record OrderDTO(
        UUID id,
        Long customerId,
        BigDecimal total,
        OrderEntity.Status status,
        List<OrderItemDTO> items
) {
}
