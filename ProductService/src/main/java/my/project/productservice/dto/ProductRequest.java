package my.project.productservice.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;

/**
 * Data to create or update a product. Images are uploaded separately.
 */
public record ProductRequest(
        @NotBlank(message = "Product name cannot be blank")
        @Size(max = 25, message = "Product name must be at most 25 symbols")
        String name,

        @NotBlank(message = "Product description cannot be blank")
        @Size(min = 10, max = 255, message = "Product description must be between 10 and 255 symbols")
        String description,

        @NotNull(message = "A product must have a price")
        @Positive(message = "Price must be greater than 0")
        BigDecimal price,

        @NotNull(message = "Quantity cannot be null")
        @PositiveOrZero(message = "Quantity must be 0 or more")
        Integer quantity,

        @NotNull(message = "A product must have a category")
        Long categoryId,

        @NotNull(message = "A product must have a brand")
        Long brandId
) {
}
