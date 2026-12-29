package my.project.orderservice.client;

import my.project.orderservice.dto.ProductAvailabilityDTO;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.service.annotation.GetExchange;
import org.springframework.web.service.annotation.HttpExchange;

/**
 * Declarative HTTP client for the Product Service: checks product availability.
 * The stock itself is reserved by a Kafka command, see {@link my.project.orderservice.service.OrderSagaService}.
 * Registered in the "product-service" group, see {@link my.project.orderservice.config.HttpClientsConfig}.
 */
@HttpExchange("/api/v1/stocks")
public interface ProductClient {

    /**
     * Retrieves the availability of a product by its unique identifier.
     *
     * @param id the unique identifier of the product whose availability to check
     * @return a {@link ProductAvailabilityDTO} object representing the availability of the product
     */
    @GetExchange("/availability/{id}")
    ProductAvailabilityDTO getProductAvailability(@PathVariable Long id);
}
