package my.project.productservice.validator;

import lombok.RequiredArgsConstructor;
import my.project.productservice.crud.EntityValidator;
import my.project.productservice.dto.ProductRequest;
import my.project.productservice.exception.DuplicateEntityException;
import my.project.productservice.repository.ProductRepository;
import org.springframework.stereotype.Component;

/**
 * Two products cannot have both the same name and the same description.
 */
@Component
@RequiredArgsConstructor
public class ProductValidator implements EntityValidator<ProductRequest, ProductRequest> {

    private final ProductRepository productRepository;

    @Override
    public void validateCreate(ProductRequest request) {
        if (productRepository.existsByNameAndDescription(request.name(), request.description())) {
            throw duplicate(request);
        }
    }

    @Override
    public void validateUpdate(Long id, ProductRequest request) {
        if (productRepository.existsByNameAndDescriptionAndIdNot(request.name(), request.description(), id)) {
            throw duplicate(request);
        }
    }

    private static DuplicateEntityException duplicate(ProductRequest request) {
        return new DuplicateEntityException("Product '%s' with the same description already exists".formatted(request.name()));
    }
}
