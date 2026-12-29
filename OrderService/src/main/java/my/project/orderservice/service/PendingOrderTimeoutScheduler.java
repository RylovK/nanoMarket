package my.project.orderservice.service;

import lombok.extern.slf4j.Slf4j;
import my.project.orderservice.messaging.OrderSagaPublisher;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.UUID;

/**
 * Finishes the sagas that got stuck: cancels orders whose reservation was never answered
 * and repeats the messages that could not be sent.
 */
@Slf4j
@Component
public class PendingOrderTimeoutScheduler {

    static final String TIMEOUT_REASON = "Stock reservation timed out";

    private final OrderTransitionService transitions;
    private final OrderSagaService orderSagaService;
    private final OrderSagaPublisher publisher;
    private final Duration pendingTimeout;

    public PendingOrderTimeoutScheduler(OrderTransitionService transitions, OrderSagaService orderSagaService,
                                        OrderSagaPublisher publisher,
                                        @Value("${order.saga.pending-timeout:5m}") Duration pendingTimeout) {
        this.transitions = transitions;
        this.orderSagaService = orderSagaService;
        this.publisher = publisher;
        this.pendingTimeout = pendingTimeout;
    }

    @Scheduled(fixedDelayString = "${order.saga.timeout-check-delay:30s}")
    public void finishStuckSagas() {
        publisher.resendAll();
        cancelExpiredOrders();
    }

    public void cancelExpiredOrders() {
        for (UUID orderId : transitions.findPendingCreatedBefore(LocalDateTime.now().minus(pendingTimeout))) {
            try {
                orderSagaService.cancelPending(orderId, TIMEOUT_REASON);
            } catch (RuntimeException e) {
                // e.g. the reply arrived at this very moment; a failed order must not stop the others
                log.warn("Order {} was not cancelled by the timeout, the next check tries again", orderId, e);
            }
        }
    }
}
