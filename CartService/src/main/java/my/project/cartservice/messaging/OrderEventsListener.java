package my.project.cartservice.messaging;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import my.project.cartservice.service.CartService;
import my.project.events.OrderConfirmedEvent;
import my.project.events.Topics;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.kafka.annotation.KafkaHandler;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

import java.time.Duration;

/**
 * Empties the customer's cart once the order is confirmed. The Order Service does not know about this step.
 */
@Slf4j
@Component
@RequiredArgsConstructor
@KafkaListener(topics = Topics.ORDER_EVENTS)
public class OrderEventsListener {

    static final String PROCESSED_EVENT_KEY_PREFIX = "cart:processed-event:";

    /** As long as Kafka keeps the records by default: an older event cannot be delivered again. */
    static final Duration PROCESSED_EVENT_TTL = Duration.ofDays(7);

    private final CartService cartService;
    private final StringRedisTemplate redis;

    /**
     * Kafka may deliver an event more than once, and by then the customer may have filled a new cart.
     * <p>
     * The event is marked as processed only after the cart is cleared: with the opposite order (SETNX first)
     * a failure in between would make the retry skip the event and leave the cart full.
     * Duplicates never run in parallel, because the events of one order share a partition.
     */
    @KafkaHandler
    public void orderConfirmed(OrderConfirmedEvent event) {
        String key = PROCESSED_EVENT_KEY_PREFIX + event.eventId();
        if (Boolean.TRUE.equals(redis.hasKey(key))) {
            log.info("Skipped duplicate event {} of order {}", event.eventId(), event.orderId());
            return;
        }
        // the cart id is the customer id
        cartService.clearCart(event.customerId());
        redis.opsForValue().set(key, "1", PROCESSED_EVENT_TTL);
    }

    /** Other event types of the topic do not affect the cart. */
    @KafkaHandler(isDefault = true)
    public void other(Object event) {
        log.debug("Ignored order event {}", event.getClass().getName());
    }
}
