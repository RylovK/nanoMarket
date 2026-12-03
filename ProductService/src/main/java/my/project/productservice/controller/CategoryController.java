package my.project.productservice.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import my.project.productservice.crud.AbstractCrudController;
import my.project.productservice.dto.CategoryFilter;
import my.project.productservice.dto.CategoryRequest;
import my.project.productservice.dto.CategoryResponse;
import my.project.productservice.dto.CategoryTreeResponse;
import my.project.productservice.service.CategoryService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Set;

@RestController
@RequestMapping("/api/v1/categories")
@Tag(name = "Category API", description = "API for category management")
public class CategoryController extends AbstractCrudController<CategoryRequest, CategoryRequest, CategoryResponse, CategoryFilter> {

    private final CategoryService categoryService;

    public CategoryController(CategoryService categoryService) {
        super(categoryService);
        this.categoryService = categoryService;
    }

    @Override
    protected Set<String> sortableProperties() {
        return Set.of("id", "name");
    }

    @GetMapping("/tree")
    @Operation(summary = "Get the category tree", description = "Top-level categories with all their subcategories")
    public List<CategoryTreeResponse> getTree() {
        return categoryService.getTree();
    }
}
