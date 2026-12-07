package my.project.productservice;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * Postgres for the integration tests. {@link ServiceConnection} replaces {@code spring.datasource.*}
 * with the container's URL and credentials; Liquibase creates the schema as in production.
 * The container lives as long as the Spring test context, which is cached and shared between test classes.
 */
@TestConfiguration(proxyBeanMethods = false)
public class TestcontainersConfiguration {

    @Bean
    @ServiceConnection
    PostgreSQLContainer postgres() {
        return new PostgreSQLContainer(ComposeImages.image("postgres"));
    }
}
