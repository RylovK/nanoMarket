package my.project.cartservice.messaging;

import my.project.cartservice.service.CartService;
import my.project.events.OrderCancelledEvent;
import my.project.events.OrderConfirmedEvent;
import my.project.events.OrderCreatedEvent;
import my.project.events.OrderLine;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class OrderEventsListenerTest {

    private static final long CUSTOMER_ID = 10L;
    private static final List<OrderLine> ITEMS = List.of(new OrderLine(1L, 2, BigDecimal.TEN));

    private final OrderConfirmedEvent event = new OrderConfirmedEvent(UUID.randomUUID(), UUID.randomUUID(),
            CUSTOMER_ID, ITEMS, BigDecimal.valueOf(20), Instant.now());
    private final String key = "cart:processed-event:" + event.eventId();

    @Mock
    private CartService cartService;

    @Mock
    private StringRedisTemplate redis;

    @Mock
    private ValueOperations<String, String> values;

    @InjectMocks
    private OrderEventsListener listener;

    @Test
    void clearsCartAndThenMarksEventAsProcessed() {
        when(redis.hasKey(key)).thenReturn(false);
        when(redis.opsForValue()).thenReturn(values);

        listener.orderConfirmed(event);

        InOrder inOrder = inOrder(cartService, values);
        inOrder.verify(cartService).clearCart(CUSTOMER_ID);
        inOrder.verify(values).set(key, "1", Duration.ofDays(7));
    }

    @Test
    void skipsDuplicate() {
        when(redis.hasKey(key)).thenReturn(true);

        listener.orderConfirmed(event);

        verifyNoInteractions(cartService);
        verify(redis, never()).opsForValue();
    }

    @Test
    void retryClearsCartWhenClearingFailed() {
        when(redis.hasKey(key)).thenReturn(false);
        when(redis.opsForValue()).thenReturn(values);
        doThrow(new RedisConnectionFailureException("down")).doNothing().when(cartService).clearCart(CUSTOMER_ID);

        // the exception reaches the error handler, which delivers the event again
        assertThatThrownBy(() -> listener.orderConfirmed(event)).isInstanceOf(RedisConnectionFailureException.class);
        verifyNoInteractions(values);

        listener.orderConfirmed(event);

        verify(cartService, times(2)).clearCart(CUSTOMER_ID);
        verify(values).set(key, "1", Duration.ofDays(7));
    }

    @Test
    void failedDuplicateCheckLeavesCartForRetry() {
        when(redis.hasKey(key)).thenThrow(new RedisConnectionFailureException("down"));

        assertThatThrownBy(() -> listener.orderConfirmed(event)).isInstanceOf(RedisConnectionFailureException.class);

        verifyNoInteractions(cartService);
    }

    @Test
    void retryMarksEventWhenMarkingFailed() {
        when(redis.hasKey(key)).thenReturn(false);
        when(redis.opsForValue()).thenReturn(values);
        doThrow(new RedisConnectionFailureException("down")).doNothing().when(values).set(key, "1", Duration.ofDays(7));

        assertThatThrownBy(() -> listener.orderConfirmed(event)).isInstanceOf(RedisConnectionFailureException.class);
        listener.orderConfirmed(event);

        verify(cartService, times(2)).clearCart(CUSTOMER_ID);
        verify(values, times(2)).set(key, "1", Duration.ofDays(7));
    }

    @Test
    void ignoresOtherEvents() {
        listener.other(new OrderCreatedEvent(UUID.randomUUID(), UUID.randomUUID(), CUSTOMER_ID, ITEMS,
                BigDecimal.valueOf(20), Instant.now()));
        listener.other(new OrderCancelledEvent(UUID.randomUUID(), UUID.randomUUID(), CUSTOMER_ID, "timeout",
                Instant.now()));

        verifyNoInteractions(cartService, redis);
    }
}
