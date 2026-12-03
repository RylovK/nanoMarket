package my.project.cartservice.service;

import my.project.cartservice.dto.ProductAvailabilityDTO;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.service.annotation.GetExchange;
import org.springframework.web.service.annotation.HttpExchange;

/**
 * Declarative HTTP client for the Product Service.
 * Registered in the "product-service" group, see {@link my.project.cartservice.config.HttpClientsConfig}.
 */
@HttpExchange("/api/v1/stocks")
public interface ProductClient {

    /**
     * Retrieves the availability details of a product by its ID.
     *
     * @param id the unique identifier of the product
     * @return a {@link ProductAvailabilityDTO} containing the product's availability information
     */
    @GetExchange("/availability/{id}")
    ProductAvailabilityDTO getProductAvailability(@PathVariable Long id);
}
