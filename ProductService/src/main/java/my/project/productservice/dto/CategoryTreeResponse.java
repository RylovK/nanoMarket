package my.project.productservice.dto;

import java.util.List;

/**
 * A category with all its subcategories, recursively.
 */
public record CategoryTreeResponse(Long id, String name, String description, List<CategoryTreeResponse> subcategories) {
}
