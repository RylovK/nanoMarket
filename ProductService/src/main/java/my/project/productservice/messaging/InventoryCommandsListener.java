package my.project.productservice.messaging;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import my.project.events.ReleaseStockCommand;
import my.project.events.ReserveStockCommand;
import my.project.events.StockReleasedEvent;
import my.project.events.StockReservationFailedEvent;
import my.project.events.StockReservedEvent;
import my.project.events.Topics;
import my.project.productservice.exception.EntityNotFoundException;
import my.project.productservice.exception.OutOfStockException;
import org.springframework.kafka.KafkaException;
import org.springframework.kafka.annotation.KafkaHandler;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Executes the stock commands of the order saga and replies to {@link Topics#INVENTORY_EVENTS}.
 * <p>
 * The reply is sent after the database transaction commits. If the send fails, the error handler delivers the command
 * again; it is already marked as processed by then, so only the remembered reply is sent. The reply is still lost
 * if the service stops between the commit and the send: a transactional outbox closes this gap in Stage 3.
 */
@Slf4j
@Component
@RequiredArgsConstructor
@KafkaListener(topics = Topics.INVENTORY_COMMANDS)
public class InventoryCommandsListener {

    private static final long SEND_TIMEOUT_SECONDS = 5;

    private final InventoryCommandHandler commandHandler;
    private final KafkaTemplate<String, Object> kafkaTemplate;

    /** Replies whose send has failed, by the {@code eventId} of the command. */
    private final Map<UUID, Object> unsentReplies = new ConcurrentHashMap<>();

    @KafkaHandler
    public void reserve(ReserveStockCommand command) {
        if (resendReply(command.eventId(), command.orderId())) {
            return;
        }
        boolean processed;
        Object reply;
        try {
            processed = commandHandler.reserve(command);
            reply = new StockReservedEvent(UUID.randomUUID(), command.orderId(), Instant.now());
        } catch (OutOfStockException | EntityNotFoundException e) {
            // a business answer, not a failure of the service: no retries, no dead-letter topic
            log.info("Reservation for order {} rejected: {}", command.orderId(), e.getMessage());
            processed = commandHandler.markProcessed(command.eventId());
            reply = new StockReservationFailedEvent(UUID.randomUUID(), command.orderId(), e.getMessage(), Instant.now());
        }
        replyIfProcessed(processed, command.eventId(), command.orderId(), reply);
    }

    @KafkaHandler
    public void release(ReleaseStockCommand command) {
        if (resendReply(command.eventId(), command.orderId())) {
            return;
        }
        boolean processed = commandHandler.release(command);
        replyIfProcessed(processed, command.eventId(), command.orderId(),
                new StockReleasedEvent(UUID.randomUUID(), command.orderId(), Instant.now()));
    }

    /**
     * Only commands belong in this topic, so anything else is a producer's mistake and must not be lost silently:
     * the exception is not retryable and moves the message to the dead-letter topic.
     */
    @KafkaHandler(isDefault = true)
    public void unknown(Object message) {
        throw new IllegalArgumentException("Unknown inventory command: " + message.getClass().getName());
    }

    private void replyIfProcessed(boolean processed, UUID commandId, UUID orderId, Object reply) {
        if (!processed) {
            log.info("Command {} for order {} is a duplicate, skipped", commandId, orderId);
            return;
        }
        unsentReplies.put(commandId, reply);
        send(orderId, reply);
        unsentReplies.remove(commandId);
    }

    /** @return {@code true} if an earlier delivery of the command was processed, but its reply was not sent until now */
    private boolean resendReply(UUID commandId, UUID orderId) {
        Object reply = unsentReplies.get(commandId);
        if (reply == null) {
            return false;
        }
        send(orderId, reply);
        unsentReplies.remove(commandId);
        return true;
    }

    /** Waits for the broker's acknowledgement, so that a failed send reaches the error handler. */
    private void send(UUID orderId, Object reply) {
        try {
            kafkaTemplate.send(Topics.INVENTORY_EVENTS, orderId.toString(), reply)
                    .get(SEND_TIMEOUT_SECONDS, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new KafkaException("Interrupted while sending the reply for order " + orderId, e);
        } catch (ExecutionException | TimeoutException e) {
            throw new KafkaException("Cannot send the reply for order " + orderId, e);
        }
    }
}
