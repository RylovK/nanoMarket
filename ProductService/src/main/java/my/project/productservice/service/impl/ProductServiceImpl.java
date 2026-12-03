package my.project.productservice.service.impl;

import jakarta.persistence.EntityNotFoundException;
import lombok.extern.slf4j.Slf4j;
import my.project.productservice.crud.AbstractEntityService;
import my.project.productservice.dto.ProductAvailabilityDTO;
import my.project.productservice.dto.ProductFilter;
import my.project.productservice.dto.ProductRequest;
import my.project.productservice.dto.ProductReservationRequest;
import my.project.productservice.dto.ProductResponse;
import my.project.productservice.entity.Product;
import my.project.productservice.entity.ProductImage;
import my.project.productservice.exception.BrandNotFoundException;
import my.project.productservice.exception.CategoryNotFoundException;
import my.project.productservice.exception.DuplicateEntityException;
import my.project.productservice.exception.OutOfStockException;
import my.project.productservice.exception.ProductNotFoundException;
import my.project.productservice.mapper.ProductMapper;
import my.project.productservice.repository.BrandRepository;
import my.project.productservice.repository.CategoryRepository;
import my.project.productservice.repository.ProductRepository;
import my.project.productservice.repository.specifications.ProductSpecification;
import my.project.productservice.service.ProductService;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Comparator;
import java.util.List;

@Slf4j
@Service
public class ProductServiceImpl
        extends AbstractEntityService<Product, ProductRequest, ProductRequest, ProductResponse, ProductFilter>
        implements ProductService {

    private final ProductRepository productRepository;
    private final BrandRepository brandRepository;
    private final CategoryRepository categoryRepository;

    public ProductServiceImpl(ProductRepository productRepository, BrandRepository brandRepository,
                              CategoryRepository categoryRepository, ProductMapper productMapper) {
        super(productRepository, productMapper);
        this.productRepository = productRepository;
        this.brandRepository = brandRepository;
        this.categoryRepository = categoryRepository;
    }

    @Override
    protected Specification<Product> toSpecification(ProductFilter filter) {
        return new ProductSpecification(filter);
    }

    @Override
    protected EntityNotFoundException notFound(Long id) {
        return new ProductNotFoundException(id);
    }

    @Override
    protected void validateCreate(ProductRequest request) {
        if (productRepository.existsByNameAndDescription(request.name(), request.description())) {
            throw duplicate(request);
        }
    }

    @Override
    protected void validateUpdate(Long id, ProductRequest request) {
        if (productRepository.existsByNameAndDescriptionAndIdNot(request.name(), request.description(), id)) {
            throw duplicate(request);
        }
    }

    @Override
    protected void beforeCreate(ProductRequest request, Product entity) {
        setReferences(request, entity);
    }

    @Override
    protected void beforeUpdate(ProductRequest request, Product entity) {
        setReferences(request, entity);
    }

    @Override
    public ProductAvailabilityDTO getProductAvailability(Long id) {
        log.debug("Getting product availability by id {}", id);
        return productRepository.findAvailabilityById(id).orElseThrow(() -> notFound(id));
    }

    @Override
    @Transactional
    public void reserveProducts(List<ProductReservationRequest> reservationRequests) {
        // A fixed lock order (by product id) prevents deadlocks between concurrent multi-product reservations
        List<ProductReservationRequest> sorted = reservationRequests.stream()
                .sorted(Comparator.comparing(ProductReservationRequest::productId))
                .toList();
        for (ProductReservationRequest request : sorted) {
            if (productRepository.decreaseStock(request.productId(), request.quantity()) == 0) {
                if (!productRepository.existsById(request.productId())) {
                    throw notFound(request.productId());
                }
                log.warn("Not enough stock to reserve {} of product {}", request.quantity(), request.productId());
                // the exception rolls back the products already decreased in this transaction
                throw new OutOfStockException("Not enough stock for product " + request.productId());
            }
        }
        log.info("Reserved products: {}", sorted);
    }

    @Override
    @Transactional
    public ProductResponse uploadImage(Long id, String urlToImage) {
        Product product = findEntity(id);
        ProductImage productImage = new ProductImage();
        productImage.setImageUrl(urlToImage);
        product.addImage(productImage); // saved by cascade
        log.info("Image for {} uploaded successfully", product.getName());
        return mapper.toResponse(productRepository.save(product));
    }

    private void setReferences(ProductRequest request, Product entity) {
        entity.setBrand(brandRepository.findById(request.brandId())
                .orElseThrow(() -> new BrandNotFoundException(request.brandId())));
        entity.setCategory(categoryRepository.findById(request.categoryId())
                .orElseThrow(() -> new CategoryNotFoundException(request.categoryId())));
    }

    private static DuplicateEntityException duplicate(ProductRequest request) {
        return new DuplicateEntityException("Product '%s' with the same description already exists".formatted(request.name()));
    }
}
