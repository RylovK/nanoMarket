package my.project.productservice.service.impl;

import jakarta.persistence.EntityNotFoundException;
import lombok.extern.slf4j.Slf4j;
import my.project.productservice.crud.AbstractEntityService;
import my.project.productservice.dto.BrandFilter;
import my.project.productservice.dto.BrandRequest;
import my.project.productservice.dto.BrandResponse;
import my.project.productservice.entity.Brand;
import my.project.productservice.exception.BrandNotFoundException;
import my.project.productservice.exception.DuplicateEntityException;
import my.project.productservice.mapper.BrandMapper;
import my.project.productservice.repository.BrandRepository;
import my.project.productservice.repository.specifications.BrandSpecification;
import my.project.productservice.service.BrandService;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Slf4j
@Service
public class BrandServiceImpl extends AbstractEntityService<Brand, BrandRequest, BrandRequest, BrandResponse, BrandFilter>
        implements BrandService {

    private final BrandRepository brandRepository;

    public BrandServiceImpl(BrandRepository brandRepository, BrandMapper brandMapper) {
        super(brandRepository, brandMapper);
        this.brandRepository = brandRepository;
    }

    @Override
    protected Specification<Brand> toSpecification(BrandFilter filter) {
        return new BrandSpecification(filter);
    }

    @Override
    protected EntityNotFoundException notFound(Long id) {
        return new BrandNotFoundException(id);
    }

    @Override
    protected void validateCreate(BrandRequest request) {
        if (brandRepository.existsByBrandName(request.brandName())) {
            throw duplicate(request);
        }
    }

    @Override
    protected void validateUpdate(Long id, BrandRequest request) {
        if (brandRepository.existsByBrandNameAndIdNot(request.brandName(), id)) {
            throw duplicate(request);
        }
    }

    @Override
    @Transactional
    public BrandResponse uploadImage(Long id, String urlToImage) {
        Brand brand = findEntity(id);
        brand.setLogoUrl(urlToImage);
        log.info("Image for brand {} uploaded", brand.getBrandName());
        return mapper.toResponse(brand);
    }

    private static DuplicateEntityException duplicate(BrandRequest request) {
        return new DuplicateEntityException("Brand '%s' already exists".formatted(request.brandName()));
    }
}
