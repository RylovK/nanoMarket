package my.project.productservice.messaging;

import my.project.events.ReleaseStockCommand;
import my.project.events.ReserveStockCommand;
import my.project.events.StockItem;
import my.project.events.StockReleasedEvent;
import my.project.events.StockReservationFailedEvent;
import my.project.events.StockReservedEvent;
import my.project.events.Topics;
import my.project.productservice.exception.OutOfStockException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.stubbing.OngoingStubbing;
import org.springframework.kafka.KafkaException;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.SendResult;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class InventoryCommandsListenerTest {

    private static final CompletableFuture<SendResult<String, Object>> SENT = CompletableFuture.completedFuture(null);
    private static final CompletableFuture<SendResult<String, Object>> NOT_SENT =
            CompletableFuture.failedFuture(new IllegalStateException("broker is down"));

    private final UUID orderId = UUID.randomUUID();
    private final ReserveStockCommand reserve =
            new ReserveStockCommand(UUID.randomUUID(), orderId, List.of(new StockItem(1L, 2)), Instant.now());
    private final ReleaseStockCommand release =
            new ReleaseStockCommand(UUID.randomUUID(), orderId, List.of(new StockItem(1L, 2)), Instant.now());

    @Mock
    private InventoryCommandHandler commandHandler;
    @Mock
    private KafkaTemplate<String, Object> kafkaTemplate;

    private InventoryCommandsListener listener;

    @BeforeEach
    void createListener() {
        listener = new InventoryCommandsListener(commandHandler, kafkaTemplate);
    }

    @Test
    void duplicatesGetNoReply() {
        when(commandHandler.reserve(reserve)).thenReturn(false);
        when(commandHandler.release(release)).thenReturn(false);

        listener.reserve(reserve);
        listener.release(release);

        verifyNoInteractions(kafkaTemplate);
    }

    @Test
    void duplicateOfRejectedReservationGetsNoReply() {
        when(commandHandler.reserve(reserve)).thenThrow(new OutOfStockException("Not enough stock"));
        when(commandHandler.markProcessed(reserve.eventId())).thenReturn(false);

        listener.reserve(reserve);

        verifyNoInteractions(kafkaTemplate);
    }

    @Test
    void redeliveryAfterFailedSendRepeatsOnlyTheReply() {
        when(commandHandler.reserve(reserve)).thenReturn(true);
        whenSent().thenReturn(NOT_SENT).thenReturn(SENT);

        assertThatThrownBy(() -> listener.reserve(reserve)).isInstanceOf(KafkaException.class);
        listener.reserve(reserve);

        // the same event twice: the consumer recognizes the copy by its eventId if the first one did arrive
        List<Object> replies = bothReplies();
        assertThat(replies.get(0)).isInstanceOf(StockReservedEvent.class).isSameAs(replies.get(1));
        verify(commandHandler).reserve(reserve);
    }

    @Test
    void redeliveryAfterFailedSendRepeatsTheRejection() {
        when(commandHandler.reserve(reserve)).thenThrow(new OutOfStockException("Not enough stock"));
        when(commandHandler.markProcessed(reserve.eventId())).thenReturn(true);
        whenSent().thenReturn(NOT_SENT).thenReturn(SENT);

        assertThatThrownBy(() -> listener.reserve(reserve)).isInstanceOf(KafkaException.class);
        listener.reserve(reserve);

        assertThat(bothReplies()).allSatisfy(reply ->
                assertThat(reply).isInstanceOfSatisfying(StockReservationFailedEvent.class,
                        event -> assertThat(event.reason()).isEqualTo("Not enough stock")));
        verify(commandHandler).reserve(reserve);
    }

    @Test
    void sentReplyIsForgotten() {
        when(commandHandler.release(release)).thenReturn(true, false);
        whenSent().thenReturn(NOT_SENT).thenReturn(SENT);

        assertThatThrownBy(() -> listener.release(release)).isInstanceOf(KafkaException.class);
        listener.release(release); // sends the reply
        listener.release(release); // an ordinary duplicate

        assertThat(bothReplies()).hasOnlyElementsOfType(StockReleasedEvent.class);
        verifyNoMoreInteractions(kafkaTemplate);
    }

    @Test
    void unknownCommandIsRejected() {
        assertThatIllegalArgumentException().isThrownBy(() -> listener.unknown("something else"));
    }

    private OngoingStubbing<CompletableFuture<SendResult<String, Object>>> whenSent() {
        return when(kafkaTemplate.send(eq(Topics.INVENTORY_EVENTS), eq(orderId.toString()), any()));
    }

    private List<Object> bothReplies() {
        ArgumentCaptor<Object> replies = ArgumentCaptor.captor();
        verify(kafkaTemplate, times(2))
                .send(eq(Topics.INVENTORY_EVENTS), eq(orderId.toString()), replies.capture());
        return replies.getAllValues();
    }
}
