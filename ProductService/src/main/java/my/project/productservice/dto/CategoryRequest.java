package my.project.productservice.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * Data to create or update a category.
 *
 * @param parentId the parent category, {@code null} for a top-level category
 */
public record CategoryRequest(
        @NotBlank(message = "Category name cannot be blank")
        @Size(min = 2, max = 25, message = "Category name must be between 2 and 25 symbols")
        String name,

        @NotBlank(message = "Category description cannot be blank")
        @Size(min = 10, max = 255, message = "Category description must be between 10 and 255 symbols")
        String description,

        Long parentId
) {
}
