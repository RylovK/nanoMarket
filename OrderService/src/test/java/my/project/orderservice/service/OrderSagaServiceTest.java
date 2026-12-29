package my.project.orderservice.service;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import my.project.events.OrderCancelledEvent;
import my.project.events.OrderConfirmedEvent;
import my.project.events.OrderCreatedEvent;
import my.project.events.OrderLine;
import my.project.events.ReleaseStockCommand;
import my.project.events.ReserveStockCommand;
import my.project.events.StockItem;
import my.project.events.StockReservationFailedEvent;
import my.project.events.StockReservedEvent;
import my.project.events.Topics;
import my.project.orderservice.dto.OrderDTO;
import my.project.orderservice.dto.OrderItemDTO;
import my.project.orderservice.entity.OrderEntity.Status;
import my.project.orderservice.entity.OrderEntity.Transition;
import my.project.orderservice.messaging.OrderSagaPublisher;
import my.project.orderservice.messaging.SagaMessage;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Captor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.kafka.KafkaException;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class OrderSagaServiceTest {

    private static final UUID ORDER_ID = UUID.randomUUID();
    private static final long CUSTOMER_ID = 7L;
    private static final BigDecimal PRICE = new BigDecimal("10.00");
    private static final BigDecimal TOTAL = new BigDecimal("20.00");

    private final StockReservedEvent reserved = new StockReservedEvent(UUID.randomUUID(), ORDER_ID, Instant.now());
    private final MeterRegistry meterRegistry = new SimpleMeterRegistry();

    @Mock
    private OrderTransitionService transitions;
    @Mock
    private OrderSagaPublisher publisher;
    @Captor
    private ArgumentCaptor<List<SagaMessage>> messages;

    private OrderSagaService service;

    @BeforeEach
    void createService() {
        service = new OrderSagaService(transitions, publisher, meterRegistry);
    }

    @Test
    void timersAreExportedBeforeTheFirstOrder() {
        assertThat(saga("confirmed").count()).isZero();
        assertThat(saga("cancelled").count()).isZero();
    }

    @Test
    void startAnnouncesTheOrderAndReservesItsStock() {
        service.start(order(Status.PENDING, null));

        verify(publisher).send(messages.capture());
        assertThat(messages.getValue()).extracting(SagaMessage::topic)
                .containsExactly(Topics.ORDER_EVENTS, Topics.INVENTORY_COMMANDS);
        assertThat(messages.getValue()).extracting(SagaMessage::orderId).containsOnly(ORDER_ID);
        assertThat(messages.getValue().getFirst().payload()).isInstanceOfSatisfying(OrderCreatedEvent.class, event -> {
            assertThat(event.customerId()).isEqualTo(CUSTOMER_ID);
            assertThat(event.total()).isEqualTo(TOTAL);
            assertThat(event.items()).containsExactly(new OrderLine(1L, 2, PRICE));
        });
        assertThat(messages.getValue().getLast().payload()).isInstanceOfSatisfying(ReserveStockCommand.class,
                command -> assertThat(command.items()).containsExactly(new StockItem(1L, 2)));
    }

    @Test
    void reservedStockConfirmsTheOrder() {
        givenReply(Status.CONFIRMED, Transition.CONFIRMED);

        service.stockReserved(reserved);

        assertThat(sentAfterEvent()).singleElement().isInstanceOf(OrderConfirmedEvent.class);
        assertThat(saga("confirmed").totalTime(TimeUnit.SECONDS)).isEqualTo(3);
        assertThat(saga("cancelled").count()).isZero();
    }

    @Test
    void lateReservationIsReleased() {
        givenReply(Status.CANCELLED, Transition.RESERVED_TOO_LATE);

        service.stockReserved(reserved);

        assertThat(sentAfterEvent()).singleElement().isInstanceOfSatisfying(ReleaseStockCommand.class,
                command -> assertThat(command.items()).containsExactly(new StockItem(1L, 2)));
        assertNothingTimed();
    }

    @Test
    void failedReservationCancelsTheOrder() {
        var failed = new StockReservationFailedEvent(UUID.randomUUID(), ORDER_ID, "Not enough stock", Instant.now());
        when(transitions.reservationFailed(failed)).thenReturn(Optional.of(
                transition(order(Status.CANCELLED, "Not enough stock"), Transition.PENDING_CANCELLED)));

        service.reservationFailed(failed);

        verify(publisher).sendOrRemember(eq(failed.eventId()), messages.capture());
        assertThat(messages.getValue()).singleElement().extracting(SagaMessage::payload)
                .isInstanceOfSatisfying(OrderCancelledEvent.class,
                        event -> assertThat(event.reason()).isEqualTo("Not enough stock"));
        assertThat(saga("cancelled").count()).isEqualTo(1);
    }

    @Test
    void duplicateEventSendsNothing() {
        when(transitions.stockReserved(reserved)).thenReturn(Optional.empty());

        service.stockReserved(reserved);

        verify(publisher, never()).sendOrRemember(any(), any());
        assertNothingTimed();
    }

    @Test
    void redeliveryAfterFailedSendOnlyRepeatsTheMessages() {
        when(publisher.resend(reserved.eventId())).thenReturn(true);

        service.stockReserved(reserved);

        verifyNoInteractions(transitions);
        assertNothingTimed();
    }

    @Test
    void failedSendReachesTheKafkaErrorHandler() {
        givenReply(Status.CONFIRMED, Transition.CONFIRMED);
        doThrow(new KafkaException("down")).when(publisher).sendOrRemember(any(), any());

        assertThatThrownBy(() -> service.stockReserved(reserved)).isInstanceOf(KafkaException.class);
    }

    @Test
    void cancellingConfirmedOrderReleasesItsStock() {
        when(transitions.changeStatus(ORDER_ID, Status.CANCELLED)).thenReturn(
                transition(order(Status.CANCELLED, "Cancelled on request"), Transition.RESERVED_CANCELLED));

        service.changeStatus(ORDER_ID, Status.CANCELLED);

        verify(publisher).sendOrRemember(any(), messages.capture());
        assertThat(messages.getValue()).extracting(SagaMessage::payload).hasExactlyElementsOfTypes(
                ReleaseStockCommand.class, OrderCancelledEvent.class);
        assertNothingTimed(); // the saga finished when the order was confirmed
    }

    @Test
    void requestSucceedsWhileKafkaIsDown() {
        OrderDTO cancelled = order(Status.CANCELLED, "Cancelled on request");
        when(transitions.changeStatus(ORDER_ID, Status.CANCELLED))
                .thenReturn(transition(cancelled, Transition.PENDING_CANCELLED));
        doThrow(new KafkaException("down")).when(publisher).sendOrRemember(any(), any());

        // the change is committed, the scheduler sends the remembered messages later
        assertThat(service.changeStatus(ORDER_ID, Status.CANCELLED)).isSameAs(cancelled);
        assertThat(saga("cancelled").count()).isEqualTo(1);
    }

    private void givenReply(Status status, Transition transition) {
        when(transitions.stockReserved(reserved)).thenReturn(Optional.of(
                transition(order(status, status == Status.CANCELLED ? "test" : null), transition)));
    }

    private List<Object> sentAfterEvent() {
        verify(publisher).sendOrRemember(eq(reserved.eventId()), messages.capture());
        return messages.getValue().stream().map(SagaMessage::payload).toList();
    }

    private void assertNothingTimed() {
        assertThat(saga("confirmed").count() + saga("cancelled").count()).isZero();
    }

    private Timer saga(String outcome) {
        return meterRegistry.get("order.saga.duration").tag("outcome", outcome).timer();
    }

    private static OrderTransition transition(OrderDTO order, Transition transition) {
        return new OrderTransition(order, transition, Duration.ofSeconds(3));
    }

    private static OrderDTO order(Status status, String failureReason) {
        return new OrderDTO(ORDER_ID, CUSTOMER_ID, TOTAL, status, failureReason,
                List.of(new OrderItemDTO(UUID.randomUUID(), 1L, PRICE, 2)));
    }
}
