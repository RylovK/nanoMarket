package my.project.productservice;

import io.micrometer.core.instrument.MeterRegistry;
import my.project.events.ReleaseStockCommand;
import my.project.events.ReserveStockCommand;
import my.project.events.StockItem;
import my.project.events.StockReleasedEvent;
import my.project.events.StockReservationFailedEvent;
import my.project.events.StockReservedEvent;
import my.project.events.Topics;
import my.project.productservice.repository.ProcessedEventRepository;
import my.project.productservice.repository.ProductRepository;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.serialization.ByteArrayDeserializer;
import org.apache.kafka.common.serialization.ByteArraySerializer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.micrometer.metrics.test.autoconfigure.AutoConfigureMetrics;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.kafka.core.ConsumerFactory;
import org.springframework.kafka.core.DefaultKafkaProducerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.core.ProducerFactory;
import org.springframework.kafka.support.KafkaHeaders;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;

import static java.util.stream.Collectors.toSet;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/**
 * Stock commands of the order saga on a real Kafka and a real Postgres: replies, idempotency, no overselling,
 * the dead-letter topic. The tests share the topics, so each one looks only at the replies to its own orders.
 */
@SpringBootTest
@AutoConfigureMetrics(export = false) // the same context (and containers) as in StockReservationIT
@Import({TestcontainersConfiguration.class, TestData.class})
class InventoryCommandsIT {

    private static final Duration TIMEOUT = Duration.ofSeconds(30);

    @Autowired
    private KafkaTemplate<String, Object> kafkaTemplate;

    @Autowired
    private ProducerFactory<?, ?> producerFactory;

    @Autowired
    private ConsumerFactory<String, Object> consumerFactory;

    @Autowired
    private ProductRepository productRepository;

    @Autowired
    private ProcessedEventRepository processedEventRepository;

    @Autowired
    private TestData testData;

    @Autowired
    private MeterRegistry meterRegistry;

    @Test
    void reservesStockAndReplies() throws Exception {
        long productId = testData.product(5);
        ReserveStockCommand command = reserve(UUID.randomUUID(), productId, 2);

        send(command.orderId(), command);

        ConsumerRecord<String, Object> reply = replies(Set.of(command.orderId()), 1).getFirst();
        assertThat(reply.key()).isEqualTo(command.orderId().toString());
        assertThat(reply.value()).isInstanceOfSatisfying(StockReservedEvent.class,
                event -> assertThat(event.orderId()).isEqualTo(command.orderId()));
        assertThat(stock(productId)).isEqualTo(3);
        assertThat(processedEventRepository.existsById(command.eventId())).isTrue();
    }

    @Test
    void rejectedReservationChangesNothing() throws Exception {
        long enough = testData.product(5);
        long scarce = testData.product(1);
        UUID orderId = UUID.randomUUID();
        ReserveStockCommand command = new ReserveStockCommand(UUID.randomUUID(), orderId,
                List.of(new StockItem(enough, 2), new StockItem(scarce, 3)), Instant.now());

        send(orderId, command);
        send(orderId, command); // a duplicate of a rejected command is skipped as well
        ReleaseStockCommand last = release(orderId, enough, 1);
        send(orderId, last);

        List<ConsumerRecord<String, Object>> replies = replies(Set.of(orderId), 2);
        assertThat(replies.getFirst().value()).isInstanceOfSatisfying(StockReservationFailedEvent.class,
                event -> assertThat(event.reason()).isEqualTo("Not enough stock for product " + scarce));
        assertThat(replies.getLast().value()).isInstanceOf(StockReleasedEvent.class);
        // the first product was decreased and then rolled back; +1 comes from the last command
        assertThat(stock(enough)).isEqualTo(6);
        assertThat(stock(scarce)).isEqualTo(1);
    }

    @Test
    void unknownProductIsRejected() throws Exception {
        ReserveStockCommand command = reserve(UUID.randomUUID(), -1, 1);

        send(command.orderId(), command);

        assertThat(replies(Set.of(command.orderId()), 1).getFirst().value())
                .isInstanceOfSatisfying(StockReservationFailedEvent.class,
                        event -> assertThat(event.reason()).isEqualTo("Product -1 not found"));
    }

    @Test
    void concurrentCommandsNeverOversell() throws Exception {
        long productId = testData.product(10);
        double failedBefore = outOfStockReservations();
        // random keys spread the commands over the partitions, which are consumed in parallel (listener.concurrency)
        List<ReserveStockCommand> commands = IntStream.range(0, 40)
                .mapToObj(_ -> reserve(UUID.randomUUID(), productId, 1)).toList();

        CompletableFuture.allOf(commands.stream()
                .map(command -> kafkaTemplate.send(Topics.INVENTORY_COMMANDS, command.orderId().toString(), command))
                .toArray(CompletableFuture[]::new)).get(30, TimeUnit.SECONDS);

        List<ConsumerRecord<String, Object>> replies =
                replies(commands.stream().map(ReserveStockCommand::orderId).collect(toSet()), 40);
        assertThat(replies).extracting(ConsumerRecord::key).doesNotHaveDuplicates();
        assertThat(replies).extracting(ConsumerRecord::value)
                .hasOnlyElementsOfTypes(StockReservedEvent.class, StockReservationFailedEvent.class)
                .filteredOn(StockReservedEvent.class::isInstance).hasSize(10);
        assertThat(stock(productId)).isZero();
        assertThat(outOfStockReservations() - failedBefore).isEqualTo(30.0);
    }

    @Test
    void duplicateReservationIsIgnored() throws Exception {
        long productId = testData.product(10);
        UUID orderId = UUID.randomUUID();
        ReserveStockCommand command = reserve(orderId, productId, 3);

        send(orderId, command);
        send(orderId, command);
        // the same key, hence the same partition: its reply means that the duplicate has been handled too
        send(orderId, release(orderId, productId, 1));

        assertThat(replies(Set.of(orderId), 2)).extracting(message -> message.value().getClass())
                .isEqualTo(List.of(StockReservedEvent.class, StockReleasedEvent.class));
        assertThat(stock(productId)).isEqualTo(10 - 3 + 1);
    }

    @Test
    void releaseRestoresStockOnce() throws Exception {
        long productId = testData.product(5);
        UUID orderId = UUID.randomUUID();
        ReleaseStockCommand command = release(orderId, productId, 2);

        send(orderId, command);
        send(orderId, command);
        send(orderId, reserve(orderId, productId, 1)); // the marker of the end, as above

        assertThat(replies(Set.of(orderId), 2)).extracting(message -> message.value().getClass())
                .isEqualTo(List.of(StockReleasedEvent.class, StockReservedEvent.class));
        assertThat(stock(productId)).isEqualTo(5 + 2 - 1);
    }

    @Test
    void invalidJsonGoesToDeadLetterTopicUnchanged() throws Exception {
        long productId = testData.product(5);
        UUID orderId = UUID.randomUUID();
        byte[] poison = "{\"eventId\": broken".getBytes(StandardCharsets.UTF_8);

        ProducerRecord<String, byte[]> message =
                new ProducerRecord<>(Topics.INVENTORY_COMMANDS, orderId.toString(), poison);
        message.headers().add("__TypeId__", ReserveStockCommand.class.getName().getBytes(StandardCharsets.UTF_8));
        var rawProducerFactory = new DefaultKafkaProducerFactory<>(producerFactory.getConfigurationProperties(),
                new StringSerializer(), new ByteArraySerializer());
        try {
            new KafkaTemplate<>(rawProducerFactory).send(message).get(30, TimeUnit.SECONDS);
        } finally {
            rawProducerFactory.destroy();
        }
        // the next command of the same partition is not blocked
        send(orderId, reserve(orderId, productId, 1));

        ConsumerRecord<String, byte[]> dead = deadLetter(orderId);
        assertThat(dead.value()).isEqualTo(poison);
        assertThat(new String(dead.headers().lastHeader("__TypeId__").value(), StandardCharsets.UTF_8))
                .isEqualTo(ReserveStockCommand.class.getName());
        assertThat(new String(dead.headers().lastHeader(KafkaHeaders.DLT_ORIGINAL_TOPIC).value(), StandardCharsets.UTF_8))
                .isEqualTo(Topics.INVENTORY_COMMANDS);
        assertThat(replies(Set.of(orderId), 1).getFirst().value()).isInstanceOf(StockReservedEvent.class);
    }

    @Test
    void unknownMessageTypeGoesToDeadLetterTopicAsJson() throws Exception {
        UUID orderId = UUID.randomUUID();
        StockReservedEvent notCommand = new StockReservedEvent(UUID.randomUUID(), orderId, Instant.now());

        send(orderId, notCommand);

        assertThat(new String(deadLetter(orderId).value(), StandardCharsets.UTF_8))
                .contains("\"eventId\":\"" + notCommand.eventId() + "\"");
    }

    private static ReserveStockCommand reserve(UUID orderId, long productId, int quantity) {
        return new ReserveStockCommand(UUID.randomUUID(), orderId,
                List.of(new StockItem(productId, quantity)), Instant.now());
    }

    private static ReleaseStockCommand release(UUID orderId, long productId, int quantity) {
        return new ReleaseStockCommand(UUID.randomUUID(), orderId,
                List.of(new StockItem(productId, quantity)), Instant.now());
    }

    private void send(UUID orderId, Object message) throws Exception {
        kafkaTemplate.send(Topics.INVENTORY_COMMANDS, orderId.toString(), message).get(30, TimeUnit.SECONDS);
    }

    private int stock(long productId) {
        return productRepository.findById(productId).orElseThrow().getQuantity();
    }

    private double outOfStockReservations() {
        return meterRegistry.counter("stock.reservation.failed", "reason", "out_of_stock").count();
    }

    /** Waits for exactly {@code count} replies to the orders. */
    private List<ConsumerRecord<String, Object>> replies(Set<UUID> orderIds, int count) {
        // Boot's settings (JSON, trusted packages), as in the services that will read this topic
        try (Consumer<String, Object> consumer = consumerFactory.createConsumer("test", "replies")) {
            return read(consumer, Topics.INVENTORY_EVENTS, orderIds, count);
        }
    }

    private ConsumerRecord<String, byte[]> deadLetter(UUID orderId) {
        try (Consumer<String, byte[]> consumer = new KafkaConsumer<>(consumerFactory.getConfigurationProperties(),
                new StringDeserializer(), new ByteArrayDeserializer())) {
            return read(consumer, Topics.dlt(Topics.INVENTORY_COMMANDS), Set.of(orderId), 1).getFirst();
        }
    }

    /** Reads the topic from the beginning, without a consumer group, until there are enough messages of the orders. */
    private static <V> List<ConsumerRecord<String, V>> read(Consumer<String, V> consumer, String topic,
                                                            Set<UUID> orderIds, int count) {
        Set<String> keys = orderIds.stream().map(UUID::toString).collect(toSet());
        List<TopicPartition> partitions = consumer.partitionsFor(topic).stream()
                .map(partition -> new TopicPartition(topic, partition.partition())).toList();
        consumer.assign(partitions);
        consumer.seekToBeginning(partitions);

        List<ConsumerRecord<String, V>> found = new ArrayList<>();
        await().atMost(TIMEOUT).pollInSameThread().pollInterval(Duration.ofMillis(10)).untilAsserted(() -> {
            consumer.poll(Duration.ofMillis(200)).forEach(message -> {
                if (keys.contains(message.key())) {
                    found.add(message);
                }
            });
            assertThat(found).hasSize(count);
        });
        return found;
    }
}
