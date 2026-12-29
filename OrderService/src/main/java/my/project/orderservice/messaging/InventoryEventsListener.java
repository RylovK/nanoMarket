package my.project.orderservice.messaging;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import my.project.events.StockReleasedEvent;
import my.project.events.StockReservationFailedEvent;
import my.project.events.StockReservedEvent;
import my.project.events.Topics;
import my.project.orderservice.service.OrderSagaService;
import org.springframework.kafka.annotation.KafkaHandler;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

/**
 * Passes the replies of the Product Service to the order saga.
 */
@Slf4j
@Component
@RequiredArgsConstructor
@KafkaListener(topics = Topics.INVENTORY_EVENTS)
public class InventoryEventsListener {

    private final OrderSagaService orderSagaService;

    @KafkaHandler
    public void stockReserved(StockReservedEvent event) {
        orderSagaService.stockReserved(event);
    }

    @KafkaHandler
    public void reservationFailed(StockReservationFailedEvent event) {
        orderSagaService.reservationFailed(event);
    }

    @KafkaHandler
    public void stockReleased(StockReleasedEvent event) {
        orderSagaService.stockReleased(event);
    }

    /** Other event types of the topic are not meant for the saga. */
    @KafkaHandler(isDefault = true)
    public void other(Object event) {
        log.debug("Ignored inventory event {}", event.getClass().getName());
    }
}
