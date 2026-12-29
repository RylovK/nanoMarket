package my.project.orderservice.messaging;

import my.project.events.Topics;

import java.util.UUID;

/**
 * An outgoing message of the order saga. The order id is the record key: messages of one order stay in order.
 */
public record SagaMessage(String topic, UUID orderId, Object payload) {

    public static SagaMessage inventoryCommand(UUID orderId, Object command) {
        return new SagaMessage(Topics.INVENTORY_COMMANDS, orderId, command);
    }

    public static SagaMessage orderEvent(UUID orderId, Object event) {
        return new SagaMessage(Topics.ORDER_EVENTS, orderId, event);
    }
}
