package my.project.productservice.service.impl;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import my.project.productservice.dto.ProductAvailabilityDTO;
import my.project.productservice.dto.ProductDTO;
import my.project.productservice.dto.ProductFilter;
import my.project.productservice.dto.ProductReservationRequest;
import my.project.productservice.entity.Brand;
import my.project.productservice.entity.Category;
import my.project.productservice.entity.Product;
import my.project.productservice.entity.ProductImage;
import my.project.productservice.exception.BrandNotFoundException;
import my.project.productservice.exception.CategoryNotFoundException;
import my.project.productservice.exception.OutOfStockException;
import my.project.productservice.exception.ProductNotFoundException;
import my.project.productservice.mapper.ProductMapper;
import my.project.productservice.repository.BrandRepository;
import my.project.productservice.repository.CategoryRepository;
import my.project.productservice.repository.ProductImageRepository;
import my.project.productservice.repository.ProductRepository;
import my.project.productservice.repository.specifications.ProductSpecification;
import my.project.productservice.service.ProductService;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Comparator;
import java.util.List;
import java.util.Optional;

@Service
@Transactional(readOnly = true)
@RequiredArgsConstructor
@Slf4j
public class ProductServiceImpl implements ProductService {

    private final ProductRepository productRepository;
    private final BrandRepository brandRepository;
    private final CategoryRepository categoryRepository;
    private final ProductMapper productMapper;
    private final ProductImageRepository productImageRepository;

    @Override
    public Page<ProductDTO> getAllProducts(ProductFilter filter, Pageable pageable) {
        log.debug("Getting products by {}", filter);
        return productRepository.findAll(new ProductSpecification(filter), pageable).map(productMapper::toProductDTO);
    }

    @Override
    public ProductDTO getProductById(Long id) {
        log.debug("Getting product by id {}", id);
        return productRepository.findById(id).map(productMapper::toProductDTO).orElseThrow(ProductNotFoundException::new);
    }


    @Transactional
    @Override
    public ProductDTO createProduct(ProductDTO productDTO) {
        Brand brand = brandRepository.findById(productDTO.brand().id()).orElseThrow(BrandNotFoundException::new);
        Category category = categoryRepository.findById(productDTO.category().id()).orElseThrow(CategoryNotFoundException::new);
        Product product = productMapper.toProduct(productDTO);
        product.setBrand(brand);
        product.setCategory(category);
        Product saved = productRepository.save(product);
        log.info("Saved product {}", saved.getName());
        return productMapper.toProductDTO(saved);
    }


    @Transactional
    @Override
    public ProductDTO updateProduct(Long id, ProductDTO productDTO) {
        Brand brand = brandRepository.findById(productDTO.brand().id()).orElseThrow(BrandNotFoundException::new);
        Category category = categoryRepository.findById(productDTO.category().id()).orElseThrow(CategoryNotFoundException::new);
        Product product = productRepository.findById(id).orElseThrow(ProductNotFoundException::new);
        Product updated = productMapper.updateProductDTO(productDTO, product);
        updated.setBrand(brand);
        updated.setCategory(category);
        Product saved = productRepository.save(updated);
        log.info("Product with ID {} successfully updated", id);
        return productMapper.toProductDTO(saved);
    }

    @Transactional
    @Override
    public boolean deleteProduct(Long id) {
        Optional<Product> founded = productRepository.findById(id);
        if (founded.isPresent()) {
            productRepository.delete(founded.get());
            log.info("Product with ID {} successfully deleted", id);
            return true;
        }
        return false;
    }

    @Override
    public ProductAvailabilityDTO getProductAvailability(Long id) {
        log.debug("Getting product availability by id {}", id);
        return productRepository.findAvailabilityById(id).orElseThrow(ProductNotFoundException::new);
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
                    throw new ProductNotFoundException();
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
    public ProductDTO uploadImage(Long id, String urlToImage) {
        Product product = productRepository.findById(id).orElseThrow(ProductNotFoundException::new);
        ProductImage productImage = new ProductImage();
        productImage.setImageUrl(urlToImage);
        productImage.setProduct(product);
        product.addImage(productImage);
        productImageRepository.save(productImage);
        Product saved = productRepository.save(product);
        log.info("Image for {} uploaded successfully", product.getName());
        return productMapper.toProductDTO(saved);
    }
}
