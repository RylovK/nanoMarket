package my.project.productservice.service.impl;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.extern.slf4j.Slf4j;
import my.project.events.StockItem;
import my.project.productservice.crud.AbstractEntityService;
import my.project.productservice.dto.ProductAvailabilityDTO;
import my.project.productservice.dto.ProductFilter;
import my.project.productservice.dto.ProductRequest;
import my.project.productservice.dto.ProductResponse;
import my.project.productservice.entity.Brand;
import my.project.productservice.entity.Category;
import my.project.productservice.entity.Product;
import my.project.productservice.exception.EntityNotFoundException;
import my.project.productservice.entity.ProductImage;
import my.project.productservice.exception.OutOfStockException;
import my.project.productservice.mapper.ProductMapper;
import my.project.productservice.repository.BrandRepository;
import my.project.productservice.repository.CategoryRepository;
import my.project.productservice.repository.ProductRepository;
import my.project.productservice.repository.specifications.ProductSpecification;
import my.project.productservice.service.ProductService;
import my.project.productservice.validator.ProductValidator;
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

    private static final String RESERVATION_FAILED_METRIC = "stock.reservation.failed";
    private static final String REASON_TAG = "reason";
    private static final String REASON_OUT_OF_STOCK = "out_of_stock";
    private static final String REASON_NOT_FOUND = "not_found";

    private final ProductRepository productRepository;
    private final BrandRepository brandRepository;
    private final CategoryRepository categoryRepository;
    private final Counter outOfStockReservations;
    private final Counter notFoundReservations;

    public ProductServiceImpl(ProductRepository productRepository, BrandRepository brandRepository,
                              CategoryRepository categoryRepository, ProductMapper productMapper,
                              ProductValidator productValidator, MeterRegistry meterRegistry) {
        super(Product.class, productRepository, productMapper, productValidator);
        this.productRepository = productRepository;
        this.brandRepository = brandRepository;
        this.categoryRepository = categoryRepository;
        // registered at startup, so that 0 is exported before the first failure: Prometheus increase() would miss it otherwise
        this.outOfStockReservations = failedReservationCounter(meterRegistry, REASON_OUT_OF_STOCK);
        this.notFoundReservations = failedReservationCounter(meterRegistry, REASON_NOT_FOUND);
    }

    private static Counter failedReservationCounter(MeterRegistry meterRegistry, String reason) {
        return Counter.builder(RESERVATION_FAILED_METRIC)
                .description("Rejected stock reservations")
                .tag(REASON_TAG, reason)
                .register(meterRegistry);
    }

    @Override
    protected Specification<Product> toSpecification(ProductFilter filter) {
        return new ProductSpecification(filter);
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
    public void reserveProducts(List<StockItem> items) {
        List<StockItem> sorted = inLockOrder(items);
        for (StockItem item : sorted) {
            if (productRepository.decreaseStock(item.productId(), item.quantity()) == 0) {
                if (!productRepository.existsById(item.productId())) {
                    notFoundReservations.increment();
                    throw notFound(item.productId());
                }
                log.warn("Not enough stock to reserve {} of product {}", item.quantity(), item.productId());
                outOfStockReservations.increment();
                // the exception rolls back the products already decreased in this transaction
                throw new OutOfStockException("Not enough stock for product " + item.productId());
            }
        }
        log.info("Reserved products: {}", sorted);
    }

    @Override
    @Transactional
    public void releaseProducts(List<StockItem> items) {
        List<StockItem> sorted = inLockOrder(items);
        for (StockItem item : sorted) {
            if (productRepository.increaseStock(item.productId(), item.quantity()) == 0) {
                log.warn("Cannot return {} of product {} to the stock: the product does not exist",
                        item.quantity(), item.productId());
            }
        }
        log.info("Released products: {}", sorted);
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

    /** A fixed lock order (by product id) prevents deadlocks between concurrent multi-product reservations and releases. */
    private static List<StockItem> inLockOrder(List<StockItem> items) {
        return items.stream()
                .sorted(Comparator.comparing(StockItem::productId))
                .toList();
    }

    private void setReferences(ProductRequest request, Product entity) {
        entity.setBrand(brandRepository.findById(request.brandId())
                .orElseThrow(() -> new EntityNotFoundException(Brand.class, request.brandId())));
        entity.setCategory(categoryRepository.findById(request.categoryId())
                .orElseThrow(() -> new EntityNotFoundException(Category.class, request.categoryId())));
    }
}
