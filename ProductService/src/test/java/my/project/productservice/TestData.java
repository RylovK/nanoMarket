package my.project.productservice;

import my.project.productservice.dto.BrandRequest;
import my.project.productservice.dto.CategoryRequest;
import my.project.productservice.dto.ProductRequest;
import my.project.productservice.service.BrandService;
import my.project.productservice.service.CategoryService;
import my.project.productservice.service.ProductService;
import org.springframework.boot.test.context.TestComponent;

import java.math.BigDecimal;
import java.util.UUID;

/**
 * Creates test entities through the services. Names are unique, so the tests share one database
 * (and one cached Spring context) without cleaning it up.
 */
@TestComponent
public class TestData {

    private final BrandService brandService;
    private final CategoryService categoryService;
    private final ProductService productService;

    public TestData(BrandService brandService, CategoryService categoryService, ProductService productService) {
        this.brandService = brandService;
        this.categoryService = categoryService;
        this.productService = productService;
    }

    public static String unique(String prefix) {
        return prefix + "-" + UUID.randomUUID().toString().substring(0, 8);
    }

    public long brand() {
        return brandService.create(new BrandRequest(unique("brand"), null)).id();
    }

    public long category() {
        return categoryService.create(new CategoryRequest(unique("cat"), "Test category", null)).id();
    }

    public long product(int quantity) {
        return productService.create(new ProductRequest(unique("product"), "Test product description",
                new BigDecimal("9.99"), quantity, category(), brand())).id();
    }
}
