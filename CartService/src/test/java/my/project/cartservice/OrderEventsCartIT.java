package my.project.cartservice;

import my.project.cartservice.entity.Cart;
import my.project.cartservice.repository.CartRepository;
import my.project.events.OrderCancelledEvent;
import my.project.events.OrderConfirmedEvent;
import my.project.events.OrderCreatedEvent;
import my.project.events.OrderLine;
import my.project.events.Topics;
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
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.kafka.core.ConsumerFactory;
import org.springframework.kafka.core.DefaultKafkaProducerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.core.ProducerFactory;
import org.springframework.kafka.support.KafkaHeaders;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/**
 * Cart cleanup by order events on a real Kafka and a real Redis.
 * <p>
 * To prove that an event changed nothing, a test sends one more event with the same key, hence to the same partition:
 * once that one is processed, the earlier ones have been handled too.
 */
@SpringBootTest
@Import(TestcontainersConfiguration.class)
class OrderEventsCartIT {

    private static final Duration TIMEOUT = Duration.ofSeconds(30);
    private static final List<OrderLine> ITEMS = List.of(new OrderLine(1L, 2, BigDecimal.TEN));

    @Autowired
    private KafkaTemplate<String, Object> kafkaTemplate;

    @Autowired
    private ProducerFactory<?, ?> producerFactory;

    @Autowired
    private ConsumerFactory<?, ?> consumerFactory;

    @Autowired
    private CartRepository cartRepository;

    @Autowired
    private StringRedisTemplate redis;

    /** Every test works with its own customer and order. */
    private final long customerId = randomId();
    private final UUID orderId = UUID.randomUUID();

    @Test
    void confirmedOrderClearsOnlyCartOfItsCustomer() throws Exception {
        long anotherCustomerId = randomId();
        fillCart(customerId, Map.of(1L, 2));
        fillCart(anotherCustomerId, Map.of(1L, 1));
        OrderConfirmedEvent event = confirmed(customerId);

        send(event);

        awaitProcessed(event);
        assertThat(cartRepository.existsById(customerId)).isFalse();
        assertThat(cartItems(anotherCustomerId)).isEqualTo(Map.of(1L, 1));
        assertThat(redis.getExpire(processedKey(event), TimeUnit.HOURS)).isBetween(6 * 24L, 7 * 24L);
    }

    @Test
    void createdAndCancelledOrdersLeaveCartUntouched() throws Exception {
        fillCart(customerId, Map.of(1L, 2));

        send(new OrderCreatedEvent(UUID.randomUUID(), orderId, customerId, ITEMS, BigDecimal.valueOf(20), Instant.now()));
        send(new OrderCancelledEvent(UUID.randomUUID(), orderId, customerId, "Not enough stock", Instant.now()));
        sendLastAndAwait();

        assertThat(cartItems(customerId)).isEqualTo(Map.of(1L, 2));
        // ignored, not failed
        assertThat(deadLetters()).isEmpty();
    }

    @Test
    void duplicateEventDoesNotWipeNewCart() throws Exception {
        fillCart(customerId, Map.of(1L, 2));
        OrderConfirmedEvent event = confirmed(customerId);
        send(event);
        awaitProcessed(event);
        assertThat(cartRepository.existsById(customerId)).isFalse();

        fillCart(customerId, Map.of(7L, 3));
        send(event);
        sendLastAndAwait();

        assertThat(cartItems(customerId)).isEqualTo(Map.of(7L, 3));
    }

    @Test
    void invalidJsonGoesToDeadLetterTopicUnchanged() throws Exception {
        byte[] poison = "{\"eventId\": broken".getBytes(StandardCharsets.UTF_8);
        ProducerRecord<String, byte[]> message = new ProducerRecord<>(Topics.ORDER_EVENTS, orderId.toString(), poison);
        message.headers().add("__TypeId__", OrderConfirmedEvent.class.getName().getBytes(StandardCharsets.UTF_8));
        var rawProducerFactory = new DefaultKafkaProducerFactory<>(producerFactory.getConfigurationProperties(),
                new StringSerializer(), new ByteArraySerializer());
        try {
            new KafkaTemplate<>(rawProducerFactory).send(message).get(30, TimeUnit.SECONDS);
        } finally {
            rawProducerFactory.destroy();
        }
        // the next event of the same partition is not blocked
        sendLastAndAwait();

        // the poison message was published before the next event was handled
        List<ConsumerRecord<String, byte[]>> dead = deadLetters();
        assertThat(dead).hasSize(1);
        assertThat(dead.getFirst().value()).isEqualTo(poison);
        assertThat(header(dead.getFirst(), "__TypeId__")).isEqualTo(OrderConfirmedEvent.class.getName());
        assertThat(header(dead.getFirst(), KafkaHeaders.DLT_ORIGINAL_TOPIC)).isEqualTo(Topics.ORDER_EVENTS);
    }

    private static long randomId() {
        return ThreadLocalRandom.current().nextLong(1, Long.MAX_VALUE);
    }

    private OrderConfirmedEvent confirmed(long customerId) {
        return new OrderConfirmedEvent(UUID.randomUUID(), orderId, customerId, ITEMS, BigDecimal.valueOf(20), Instant.now());
    }

    private void send(Object event) throws Exception {
        kafkaTemplate.send(Topics.ORDER_EVENTS, orderId.toString(), event).get(30, TimeUnit.SECONDS);
    }

    /** An event of another customer in the same partition, see the class comment. */
    private void sendLastAndAwait() throws Exception {
        OrderConfirmedEvent last = confirmed(randomId());
        send(last);
        awaitProcessed(last);
    }

    private void awaitProcessed(OrderConfirmedEvent event) {
        await().atMost(TIMEOUT).until(() -> redis.hasKey(processedKey(event)));
    }

    private static String processedKey(OrderConfirmedEvent event) {
        return "cart:processed-event:" + event.eventId();
    }

    private void fillCart(long cartId, Map<Long, Integer> items) {
        Cart cart = new Cart();
        cart.setId(cartId);
        cart.getItems().putAll(items);
        cartRepository.save(cart);
    }

    private Map<Long, Integer> cartItems(long cartId) {
        return cartRepository.findById(cartId).orElseThrow().getItems();
    }

    private static String header(ConsumerRecord<?, ?> message, String name) {
        return new String(message.headers().lastHeader(name).value(), StandardCharsets.UTF_8);
    }

    /** Everything the dead-letter topic holds now for the order of this test. */
    private List<ConsumerRecord<String, byte[]>> deadLetters() {
        String topic = Topics.dlt(Topics.ORDER_EVENTS);
        try (Consumer<String, byte[]> consumer = new KafkaConsumer<>(consumerFactory.getConfigurationProperties(),
                new StringDeserializer(), new ByteArrayDeserializer())) {
            List<TopicPartition> partitions = consumer.partitionsFor(topic).stream()
                    .map(partition -> new TopicPartition(topic, partition.partition())).toList();
            consumer.assign(partitions);
            consumer.seekToBeginning(partitions);
            Map<TopicPartition, Long> ends = consumer.endOffsets(partitions);

            List<ConsumerRecord<String, byte[]>> found = new ArrayList<>();
            await().atMost(TIMEOUT).pollInSameThread().pollInterval(Duration.ofMillis(10)).until(() -> {
                consumer.poll(Duration.ofMillis(200)).forEach(message -> {
                    if (orderId.toString().equals(message.key())) {
                        found.add(message);
                    }
                });
                return ends.entrySet().stream().allMatch(end -> consumer.position(end.getKey()) >= end.getValue());
            });
            return found;
        }
    }
}
