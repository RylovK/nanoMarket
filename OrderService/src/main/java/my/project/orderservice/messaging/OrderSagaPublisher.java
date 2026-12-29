package my.project.orderservice.messaging;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.kafka.KafkaException;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Sends the messages of the saga and remembers the ones that could not be sent.
 * <p>
 * Messages describe a change that is already committed, so they must not be dropped when Kafka is unavailable.
 * A repeated message keeps its {@code eventId}, and the consumers skip a copy. The memory does not survive a restart
 * of the service: a transactional outbox closes this gap in Stage 3.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class OrderSagaPublisher {

    private static final long SEND_TIMEOUT_SECONDS = 5;

    private final KafkaTemplate<String, Object> kafkaTemplate;

    private final Map<UUID, List<SagaMessage>> unsent = new ConcurrentHashMap<>();

    /**
     * Sends the messages in the given order and waits for the broker's acknowledgements.
     *
     * @throws KafkaException if a message was not sent; nothing is remembered
     */
    public void send(List<SagaMessage> messages) {
        messages.forEach(this::send);
    }

    /**
     * Like {@link #send(List)}, but in case of a failure the messages are remembered under the key.
     *
     * @throws KafkaException if a message was not sent; {@link #resend} repeats all of them
     */
    public void sendOrRemember(UUID key, List<SagaMessage> messages) {
        try {
            send(messages);
        } catch (RuntimeException e) {
            unsent.put(key, messages);
            throw e;
        }
    }

    /**
     * Repeats the messages remembered under the key.
     *
     * @return {@code false} if there are none
     * @throws KafkaException if they were not sent again; they stay remembered
     */
    public boolean resend(UUID key) {
        List<SagaMessage> messages = unsent.remove(key);
        if (messages == null) {
            return false;
        }
        sendOrRemember(key, messages);
        return true;
    }

    /** Repeats everything remembered; stops at the first failure, the rest waits for the next call. */
    public void resendAll() {
        for (UUID key : unsent.keySet()) {
            try {
                resend(key);
            } catch (KafkaException e) {
                log.warn("Kafka is still unavailable, unsent message groups: {}", unsent.size(), e);
                return;
            }
        }
    }

    private void send(SagaMessage message) {
        try {
            kafkaTemplate.send(message.topic(), message.orderId().toString(), message.payload())
                    .get(SEND_TIMEOUT_SECONDS, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new KafkaException("Interrupted while sending " + describe(message), e);
        } catch (ExecutionException | TimeoutException e) {
            throw new KafkaException("Cannot send " + describe(message), e);
        }
    }

    private static String describe(SagaMessage message) {
        return message.payload().getClass().getSimpleName() + " of order " + message.orderId();
    }
}
