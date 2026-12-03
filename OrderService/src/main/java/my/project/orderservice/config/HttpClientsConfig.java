package my.project.orderservice.config;

import my.project.orderservice.service.CartClient;
import my.project.orderservice.service.ProductClient;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.service.registry.ImportHttpServices;

/**
 * HTTP Service Clients (Spring Framework 7).
 * <p>
 * Each group name is the Eureka service id: with no {@code spring.http.serviceclient.<group>.base-url} set,
 * Spring Cloud LoadBalancer uses {@code http://<group>} as the base URL and resolves it through Eureka.
 */
@Configuration(proxyBeanMethods = false)
@ImportHttpServices(group = "product-service", types = ProductClient.class)
@ImportHttpServices(group = "cart-service", types = CartClient.class)
public class HttpClientsConfig {
}
