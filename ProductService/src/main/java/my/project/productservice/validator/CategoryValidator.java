package my.project.productservice.validator;

import lombok.RequiredArgsConstructor;
import my.project.productservice.crud.EntityValidator;
import my.project.productservice.dto.CategoryRequest;
import my.project.productservice.exception.DuplicateEntityException;
import my.project.productservice.exception.InvalidRequestException;
import my.project.productservice.repository.CategoryRepository;
import org.springframework.stereotype.Component;

import java.util.Objects;

/**
 * A category name must be unique, and a category cannot be its own parent.
 */
@Component
@RequiredArgsConstructor
public class CategoryValidator implements EntityValidator<CategoryRequest, CategoryRequest> {

    private final CategoryRepository categoryRepository;

    @Override
    public void validateCreate(CategoryRequest request) {
        if (categoryRepository.existsByName(request.name())) {
            throw duplicate(request);
        }
    }

    @Override
    public void validateUpdate(Long id, CategoryRequest request) {
        if (Objects.equals(id, request.parentId())) {
            throw new InvalidRequestException("A category cannot be its own parent");
        }
        if (categoryRepository.existsByNameAndIdNot(request.name(), id)) {
            throw duplicate(request);
        }
    }

    private static DuplicateEntityException duplicate(CategoryRequest request) {
        return new DuplicateEntityException("Category '%s' already exists".formatted(request.name()));
    }
}
