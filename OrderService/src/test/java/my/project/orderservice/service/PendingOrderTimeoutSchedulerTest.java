package my.project.orderservice.service;

import my.project.orderservice.messaging.OrderSagaPublisher;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.OptimisticLockingFailureException;

import java.time.Duration;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class PendingOrderTimeoutSchedulerTest {

    @Mock
    private OrderTransitionService transitions;
    @Mock
    private OrderSagaService orderSagaService;
    @Mock
    private OrderSagaPublisher publisher;

    @Test
    void repeatsUnsentMessagesAndCancelsEveryExpiredOrder() {
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();
        when(transitions.findPendingCreatedBefore(any())).thenReturn(List.of(first, second));
        doThrow(new OptimisticLockingFailureException("confirmed right now"))
                .when(orderSagaService).cancelPending(first, "Stock reservation timed out");

        new PendingOrderTimeoutScheduler(transitions, orderSagaService, publisher, Duration.ofMinutes(5))
                .finishStuckSagas();

        verify(publisher).resendAll();
        verify(orderSagaService).cancelPending(second, "Stock reservation timed out");
        ArgumentCaptor<LocalDateTime> createdBefore = ArgumentCaptor.captor();
        verify(transitions).findPendingCreatedBefore(createdBefore.capture());
        assertThat(createdBefore.getValue())
                .isCloseTo(LocalDateTime.now().minusMinutes(5), within(10, ChronoUnit.SECONDS));
    }
}
