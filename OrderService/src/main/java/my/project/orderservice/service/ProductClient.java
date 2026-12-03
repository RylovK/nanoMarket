package my.project.orderservice.service;

import my.project.orderservice.dto.ProductAvailabilityDTO;
import my.project.orderservice.dto.ProductReservationRequest;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.service.annotation.GetExchange;
import org.springframework.web.service.annotation.HttpExchange;
import org.springframework.web.service.annotation.PostExchange;

import java.util.List;

/**
 * Declarative HTTP client for the Product Service: checks product availability and reserves products.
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

    /**
     * Reserves a list of products.
     *
     * @param products a list of {@link ProductReservationRequest} objects representing the products to reserve
     */
    @PostExchange("/reserve")
    void reserveProducts(@RequestBody List<ProductReservationRequest> products);
}
