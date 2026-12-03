package my.project.productservice.service;

import my.project.productservice.crud.BaseEntityService;
import my.project.productservice.dto.CategoryFilter;
import my.project.productservice.dto.CategoryRequest;
import my.project.productservice.dto.CategoryResponse;
import my.project.productservice.dto.CategoryTreeResponse;

import java.util.List;

public interface CategoryService extends BaseEntityService<CategoryRequest, CategoryRequest, CategoryResponse, CategoryFilter> {

    /**
     * @return top-level categories with all their subcategories
     */
    List<CategoryTreeResponse> getTree();
}
