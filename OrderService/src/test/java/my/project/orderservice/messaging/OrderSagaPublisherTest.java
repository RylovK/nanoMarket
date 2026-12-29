package my.project.orderservice.messaging;

import my.project.events.Topics;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.kafka.KafkaException;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.SendResult;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class OrderSagaPublisherTest {

    private static final CompletableFuture<SendResult<String, Object>> SENT = CompletableFuture.completedFuture(null);
    private static final CompletableFuture<SendResult<String, Object>> NOT_SENT =
            CompletableFuture.failedFuture(new IllegalStateException("broker is down"));

    private final UUID key = UUID.randomUUID();
    private final UUID orderId = UUID.randomUUID();
    private final List<SagaMessage> messages = List.of(
            SagaMessage.inventoryCommand(orderId, "release"), SagaMessage.orderEvent(orderId, "cancelled"));

    @Mock
    private KafkaTemplate<String, Object> kafkaTemplate;

    @InjectMocks
    private OrderSagaPublisher publisher;

    @Test
    void sendsInOrderKeyedByOrder() {
        when(kafkaTemplate.send(Topics.INVENTORY_COMMANDS, orderId.toString(), "release")).thenReturn(SENT);
        when(kafkaTemplate.send(Topics.ORDER_EVENTS, orderId.toString(), "cancelled")).thenReturn(SENT);

        publisher.sendOrRemember(key, messages);

        var inOrder = inOrder(kafkaTemplate);
        inOrder.verify(kafkaTemplate).send(Topics.INVENTORY_COMMANDS, orderId.toString(), "release");
        inOrder.verify(kafkaTemplate).send(Topics.ORDER_EVENTS, orderId.toString(), "cancelled");
        assertThat(publisher.resend(key)).isFalse();
    }

    @Test
    void failedMessagesStayRememberedUntilTheyAreSent() {
        when(kafkaTemplate.send(Topics.INVENTORY_COMMANDS, orderId.toString(), "release"))
                .thenReturn(NOT_SENT).thenReturn(NOT_SENT).thenReturn(SENT);
        when(kafkaTemplate.send(Topics.ORDER_EVENTS, orderId.toString(), "cancelled")).thenReturn(SENT);

        assertThatThrownBy(() -> publisher.sendOrRemember(key, messages)).isInstanceOf(KafkaException.class);
        assertThatThrownBy(() -> publisher.resend(key)).isInstanceOf(KafkaException.class);
        publisher.resendAll();
        publisher.resendAll(); // nothing is left

        verify(kafkaTemplate, times(3)).send(Topics.INVENTORY_COMMANDS, orderId.toString(), "release");
        verify(kafkaTemplate).send(Topics.ORDER_EVENTS, orderId.toString(), "cancelled");
        verifyNoMoreInteractions(kafkaTemplate);
    }

    @Test
    void plainSendRemembersNothing() {
        when(kafkaTemplate.send(Topics.INVENTORY_COMMANDS, orderId.toString(), "release")).thenReturn(NOT_SENT);

        assertThatThrownBy(() -> publisher.send(messages)).isInstanceOf(KafkaException.class);
        publisher.resendAll();

        verify(kafkaTemplate).send(Topics.INVENTORY_COMMANDS, orderId.toString(), "release");
        verifyNoMoreInteractions(kafkaTemplate);
    }
}
