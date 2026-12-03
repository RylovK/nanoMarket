package my.project.productservice.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;

import java.util.Set;

/**
 * Data transfer object (DTO) representing a product category.
 * Contains information about the category's name, description, parent category,
 * and subcategories.
 *
 * @param parentId      the unique identifier of the parent category, {@code null} for a top-level category
 * @param subcategories child categories of this category, never {@code null}
 */
public record CategoryDTO(
        Long id,

        @NotBlank(message = "Category name cannot be blank")
        @Size(min = 2, max = 25, message = "Category name must be between 2 and 25 symbols")
        String name,

        @NotEmpty(message = "Category description cannot be empty")
        @Size(min = 10, max = 255, message = "Category description must be between 10 and 255 symbols")
        String description,

        Long parentId,

        Set<CategoryDTO> subcategories
) {
    public CategoryDTO {
        subcategories = subcategories == null ? Set.of() : Set.copyOf(subcategories);
    }
}
