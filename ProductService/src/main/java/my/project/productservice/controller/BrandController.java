package my.project.productservice.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import my.project.productservice.crud.AbstractCrudController;
import my.project.productservice.dto.BrandFilter;
import my.project.productservice.dto.BrandRequest;
import my.project.productservice.dto.BrandResponse;
import my.project.productservice.service.BrandService;
import my.project.productservice.service.FileUploadService;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.util.Set;

@RestController
@RequestMapping("/api/v1/brands")
@Tag(name = "Brand API", description = "API for brand management")
public class BrandController extends AbstractCrudController<BrandRequest, BrandRequest, BrandResponse, BrandFilter> {

    private final BrandService brandService;
    private final FileUploadService fileUploadService;

    public BrandController(BrandService brandService, FileUploadService fileUploadService) {
        super(brandService);
        this.brandService = brandService;
        this.fileUploadService = fileUploadService;
    }

    @Override
    protected Set<String> sortableProperties() {
        return Set.of("id", "brandName");
    }

    @PostMapping(path = "/{id}", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @Operation(summary = "Upload a brand logo", description = "Upload an image and set it as the logo of the brand")
    public BrandResponse uploadBrandImage(@PathVariable Long id,
                                          @RequestParam("file") @Parameter(description = "Image file to upload") MultipartFile file) {
        String url = fileUploadService.uploadFile(file, "brand-images");
        return brandService.uploadImage(id, url);
    }
}
