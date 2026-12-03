package my.project.productservice.service;

import my.project.productservice.crud.BaseEntityService;
import my.project.productservice.dto.ProductAvailabilityDTO;
import my.project.productservice.dto.ProductFilter;
import my.project.productservice.dto.ProductRequest;
import my.project.productservice.dto.ProductReservationRequest;
import my.project.productservice.dto.ProductResponse;

import java.util.List;

public interface ProductService extends BaseEntityService<ProductRequest, ProductRequest, ProductResponse, ProductFilter> {

    /**
     * @param id product ID
     * @return price and quantity in stock of the product
     */
    ProductAvailabilityDTO getProductAvailability(Long id);

    /**
     * Takes the requested quantities from the stock, all or nothing.
     *
     * @param reservationRequests products and quantities to reserve
     * @throws my.project.productservice.exception.OutOfStockException      if a product does not have enough stock
     * @throws my.project.productservice.exception.ProductNotFoundException if a product does not exist
     */
    void reserveProducts(List<ProductReservationRequest> reservationRequests);

    /**
     * Adds an image to the product.
     *
     * @param id         product ID
     * @param urlToImage URL of the uploaded image
     * @return the updated product
     */
    ProductResponse uploadImage(Long id, String urlToImage);
}
