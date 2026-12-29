package my.project.cartservice;

import com.redis.testcontainers.RedisContainer;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.testcontainers.kafka.KafkaContainer;

/**
 * Redis and Kafka for the integration tests. {@link ServiceConnection} replaces {@code spring.data.redis.*}
 * (host, port, password) and {@code spring.kafka.bootstrap-servers} with the settings of the containers.
 */
@TestConfiguration(proxyBeanMethods = false)
public class TestcontainersConfiguration {

    @Bean
    @ServiceConnection
    RedisContainer redis() {
        return new RedisContainer(ComposeImages.image("redis"));
    }

    @Bean
    @ServiceConnection
    KafkaContainer kafka() {
        return new KafkaContainer(ComposeImages.image("kafka"));
    }
}
