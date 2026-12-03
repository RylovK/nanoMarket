package my.project.productservice.dto;

import io.swagger.v3.oas.annotations.Parameter;

/**
 * Optional criteria for searching brands, bound from query parameters. A {@code null} criterion is not applied.
 *
 * @param name part of the brand name, case-insensitive
 */
public record BrandFilter(
        @Parameter(description = "Part of the brand name, case-insensitive", example = "sams")
        String name
) {
}
