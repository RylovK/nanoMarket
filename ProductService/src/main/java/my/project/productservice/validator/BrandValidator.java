package my.project.productservice.validator;

import lombok.RequiredArgsConstructor;
import my.project.productservice.crud.EntityValidator;
import my.project.productservice.dto.BrandRequest;
import my.project.productservice.exception.DuplicateEntityException;
import my.project.productservice.repository.BrandRepository;
import org.springframework.stereotype.Component;

/**
 * A brand name must be unique.
 */
@Component
@RequiredArgsConstructor
public class BrandValidator implements EntityValidator<BrandRequest, BrandRequest> {

    private final BrandRepository brandRepository;

    @Override
    public void validateCreate(BrandRequest request) {
        if (brandRepository.existsByBrandName(request.brandName())) {
            throw duplicate(request);
        }
    }

    @Override
    public void validateUpdate(Long id, BrandRequest request) {
        if (brandRepository.existsByBrandNameAndIdNot(request.brandName(), id)) {
            throw duplicate(request);
        }
    }

    private static DuplicateEntityException duplicate(BrandRequest request) {
        return new DuplicateEntityException("Brand '%s' already exists".formatted(request.brandName()));
    }
}
