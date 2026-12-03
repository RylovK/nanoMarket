package my.project.productservice.dto;

import java.math.BigDecimal;
import java.util.List;

/**
 * A product with its category, brand and image URLs.
 */
public record ProductResponse(
        Long id,
        String name,
        String description,
        BigDecimal price,
        Integer quantity,
        CategoryResponse category,
        BrandResponse brand,
        List<String> images
) {
}
