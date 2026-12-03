package my.project.productservice.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.hibernate.validator.constraints.URL;

/**
 * Data to create or update a brand.
 */
public record BrandRequest(
        @NotBlank(message = "Brand name cannot be blank")
        @Size(max = 50, message = "Brand name must be at most 50 symbols")
        String brandName,

        @URL(message = "Invalid URL format")
        String logoUrl
) {
}
