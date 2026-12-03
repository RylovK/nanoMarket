package my.project.productservice.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;
import java.util.List;

/**
 * Data transfer object (DTO) representing a product.
 * Contains details such as the product's name, description, price, quantity,
 * associated category, brand, and images.
 */
public record ProductDTO(
        Long id,

        @NotBlank(message = "Product name cannot be blank")
        @Size(min = 1, max = 25, message = "Product name must be between 1 and 25 symbols")
        String name,

        @NotBlank(message = "Product description cannot be blank")
        @Size(min = 10, max = 255, message = "Product description must be between 10 and 255 symbols")
        String description,

        @NotNull(message = "A product must have a price")
        BigDecimal price,

        @NotNull(message = "Quantity cannot be null")
        @Positive(message = "Quantity must be 0 or more")
        Integer quantity,

        @NotNull(message = "A product must have a category")
        CategoryDTO category,

        @NotNull(message = "A product must have a brand")
        BrandDTO brand,

        List<String> images
) {
}
