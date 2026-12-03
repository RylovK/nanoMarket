package my.project.cartservice.config;

import my.project.cartservice.service.ProductClient;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.service.registry.ImportHttpServices;

/**
 * HTTP Service Clients (Spring Framework 7).
 * <p>
 * The group name is the Eureka service id: with no {@code spring.http.serviceclient.<group>.base-url} set,
 * Spring Cloud LoadBalancer uses {@code http://<group>} as the base URL and resolves it through Eureka.
 */
@Configuration(proxyBeanMethods = false)
@ImportHttpServices(group = "product-service", types = ProductClient.class)
public class HttpClientsConfig {
}
