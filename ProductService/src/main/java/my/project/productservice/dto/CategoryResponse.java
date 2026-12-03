package my.project.productservice.dto;

/**
 * A category without its subcategories.
 *
 * @param parentId the parent category, {@code null} for a top-level category
 */
public record CategoryResponse(Long id, String name, String description, Long parentId) {
}
