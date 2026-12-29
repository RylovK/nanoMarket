package my.project.productservice;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * Postgres and Kafka for the integration tests. {@link ServiceConnection} replaces {@code spring.datasource.*}
 * and {@code spring.kafka.bootstrap-servers} with the settings of the containers; Liquibase creates the schema as in production.
 * The containers live as long as the Spring test context, which is cached and shared between test classes.
 */
@TestConfiguration(proxyBeanMethods = false)
public class TestcontainersConfiguration {

    @Bean
    @ServiceConnection
    PostgreSQLContainer postgres() {
        return new PostgreSQLContainer(ComposeImages.image("postgres"));
    }

    @Bean
    @ServiceConnection
    KafkaContainer kafka() {
        return new KafkaContainer(ComposeImages.image("kafka"));
    }
}
