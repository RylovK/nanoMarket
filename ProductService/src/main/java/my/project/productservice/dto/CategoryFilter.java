package my.project.productservice.dto;

import io.swagger.v3.oas.annotations.Parameter;

/**
 * Optional criteria for searching categories, bound from query parameters. A {@code null} criterion is not applied.
 *
 * @param name     part of the category name, case-insensitive
 * @param parentId direct parent category ID
 */
public record CategoryFilter(
        @Parameter(description = "Part of the category name, case-insensitive", example = "phone")
        String name,

        @Parameter(description = "Direct parent category ID", example = "1")
        Long parentId
) {
}
