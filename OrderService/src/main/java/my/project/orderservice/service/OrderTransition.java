package my.project.orderservice.service;

import my.project.orderservice.dto.OrderDTO;
import my.project.orderservice.entity.OrderEntity;

import java.time.Duration;

/**
 * A committed change of an order.
 *
 * @param order      the order after the change
 * @param transition what the change means for the other services
 * @param age        time since the order was created
 */
public record OrderTransition(OrderDTO order, OrderEntity.Transition transition, Duration age) {
}
