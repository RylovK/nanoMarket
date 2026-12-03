package my.project.productservice.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import my.project.productservice.crud.AbstractCrudController;
import my.project.productservice.dto.ProductFilter;
import my.project.productservice.dto.ProductRequest;
import my.project.productservice.dto.ProductResponse;
import my.project.productservice.service.FileUploadService;
import my.project.productservice.service.ProductService;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.util.Set;

@RestController
@RequestMapping("/api/v1/products")
@Tag(name = "Product API", description = "API for product management")
public class ProductController extends AbstractCrudController<ProductRequest, ProductRequest, ProductResponse, ProductFilter> {

    private final ProductService productService;
    private final FileUploadService fileUploadService;

    public ProductController(ProductService productService, FileUploadService fileUploadService) {
        super(productService);
        this.productService = productService;
        this.fileUploadService = fileUploadService;
    }

    @Override
    protected Set<String> sortableProperties() {
        return Set.of("id", "name", "price", "quantity");
    }

    @PostMapping(path = "/{id}", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @Operation(summary = "Upload a product image", description = "Upload an image and add it to the product")
    public ProductResponse uploadProductImage(@PathVariable Long id,
                                              @RequestParam("file") @Parameter(description = "Image file to upload") MultipartFile file) {
        String url = fileUploadService.uploadFile(file, "product-images");
        return productService.uploadImage(id, url);
    }
}
