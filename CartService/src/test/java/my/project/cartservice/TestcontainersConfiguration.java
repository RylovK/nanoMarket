package my.project.cartservice;

import com.redis.testcontainers.RedisContainer;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;

/**
 * Redis for the integration tests. {@link ServiceConnection} replaces {@code spring.data.redis.*}
 * (host, port, password) with the container's settings.
 */
@TestConfiguration(proxyBeanMethods = false)
public class TestcontainersConfiguration {

    @Bean
    @ServiceConnection
    RedisContainer redis() {
        return new RedisContainer(ComposeImages.image("redis"));
    }
}
