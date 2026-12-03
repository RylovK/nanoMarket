package my.project.productservice.dto;

import io.swagger.v3.oas.annotations.Parameter;

/**
 * Optional criteria for searching products, bound from query parameters
 * ({@code ?name=galaxy&categoryId=1&brandId=2}). A {@code null} criterion is not applied.
 *
 * @param name       part of the product name, case-insensitive
 * @param categoryId exact category ID
 * @param brandId    exact brand ID
 */
public record ProductFilter(
        @Parameter(description = "Part of the product name, case-insensitive", example = "galaxy")
        String name,

        @Parameter(description = "Category ID (exact match)", example = "1")
        Long categoryId,

        @Parameter(description = "Brand ID (exact match)", example = "1")
        Long brandId
) {
}
