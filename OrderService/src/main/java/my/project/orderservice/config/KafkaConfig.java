package my.project.orderservice.config;

import my.project.events.Topics;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.serialization.ByteArraySerializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.TopicBuilder;
import org.springframework.kafka.core.DefaultKafkaProducerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.core.ProducerFactory;
import org.springframework.kafka.listener.DeadLetterPublishingRecoverer;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.kafka.support.ExponentialBackOffWithMaxRetries;
import org.springframework.kafka.support.serializer.DelegatingByTypeSerializer;
import org.springframework.kafka.support.serializer.DeserializationException;
import org.springframework.kafka.support.serializer.JacksonJsonSerializer;
import org.springframework.messaging.converter.MessageConversionException;

import java.util.Map;

/**
 * Topics and error handling. The producer, the consumer and the listener containers are configured by Spring Boot
 * from {@code spring.kafka.*}; Boot also applies the error handler below to the listener containers.
 */
@Configuration(proxyBeanMethods = false)
public class KafkaConfig {

    private static final int PARTITIONS = 3;
    private static final int REPLICAS = 1;

    private static final int MAX_RETRIES = 3;
    private static final long INITIAL_RETRY_INTERVAL_MS = 200;
    private static final double RETRY_MULTIPLIER = 2.0;

    @Bean
    NewTopic inventoryCommandsTopic() {
        return topic(Topics.INVENTORY_COMMANDS);
    }

    @Bean
    NewTopic inventoryEventsTopic() {
        return topic(Topics.INVENTORY_EVENTS);
    }

    @Bean
    NewTopic orderEventsTopic() {
        return topic(Topics.ORDER_EVENTS);
    }

    /** As many partitions as the source topic has: a failed record keeps its partition number. */
    @Bean
    NewTopic inventoryEventsDeadLetterTopic() {
        return topic(Topics.dlt(Topics.INVENTORY_EVENTS));
    }

    @Bean
    NewTopic orderEventsDeadLetterTopic() {
        return topic(Topics.dlt(Topics.ORDER_EVENTS));
    }

    private static NewTopic topic(String name) {
        return TopicBuilder.name(name).partitions(PARTITIONS).replicas(REPLICAS).build();
    }

    /**
     * A value that could not be deserialized is published as the original bytes: the JSON serializer
     * would turn them into a base64 string. Other failed messages are written as JSON again.
     * <p>
     * Not a default candidate (like the template below), so Boot still creates its own producer factory and template.
     */
    @Bean(defaultCandidate = false)
    ProducerFactory<String, Object> deadLetterProducerFactory(ProducerFactory<?, ?> producerFactory) {
        return new DefaultKafkaProducerFactory<>(producerFactory.getConfigurationProperties(),
                new StringSerializer(),
                new DelegatingByTypeSerializer(Map.of(
                        byte[].class, new ByteArraySerializer(),
                        Object.class, new JacksonJsonSerializer<>()), true));
    }

    @Bean(defaultCandidate = false)
    KafkaTemplate<String, Object> deadLetterKafkaTemplate(
            @Qualifier("deadLetterProducerFactory") ProducerFactory<String, Object> deadLetterProducerFactory) {
        return new KafkaTemplate<>(deadLetterProducerFactory);
    }

    /**
     * Retries a failed message with growing pauses, then moves it to the dead-letter topic,
     * so one bad message does not block its partition.
     */
    @Bean
    DefaultErrorHandler kafkaErrorHandler(
            @Qualifier("deadLetterKafkaTemplate") KafkaTemplate<String, Object> deadLetterKafkaTemplate) {
        DeadLetterPublishingRecoverer recoverer = new DeadLetterPublishingRecoverer(deadLetterKafkaTemplate,
                (message, _) -> new TopicPartition(Topics.dlt(message.topic()), message.partition()));

        ExponentialBackOffWithMaxRetries backOff = new ExponentialBackOffWithMaxRetries(MAX_RETRIES);
        backOff.setInitialInterval(INITIAL_RETRY_INTERVAL_MS);
        backOff.setMultiplier(RETRY_MULTIPLIER);

        DefaultErrorHandler errorHandler = new DefaultErrorHandler(recoverer, backOff);
        // the same message fails the same way again
        errorHandler.addNotRetryableExceptions(DeserializationException.class, MessageConversionException.class,
                IllegalArgumentException.class);
        return errorHandler;
    }
}
