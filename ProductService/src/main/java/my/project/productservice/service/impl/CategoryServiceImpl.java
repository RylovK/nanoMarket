package my.project.productservice.service.impl;

import jakarta.persistence.EntityNotFoundException;
import lombok.extern.slf4j.Slf4j;
import my.project.productservice.crud.AbstractEntityService;
import my.project.productservice.dto.CategoryFilter;
import my.project.productservice.dto.CategoryRequest;
import my.project.productservice.dto.CategoryResponse;
import my.project.productservice.dto.CategoryTreeResponse;
import my.project.productservice.entity.Category;
import my.project.productservice.exception.CategoryNotFoundException;
import my.project.productservice.exception.DuplicateEntityException;
import my.project.productservice.exception.InvalidRequestException;
import my.project.productservice.mapper.CategoryMapper;
import my.project.productservice.repository.CategoryRepository;
import my.project.productservice.repository.specifications.CategorySpecification;
import my.project.productservice.service.CategoryService;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Objects;

@Slf4j
@Service
public class CategoryServiceImpl
        extends AbstractEntityService<Category, CategoryRequest, CategoryRequest, CategoryResponse, CategoryFilter>
        implements CategoryService {

    private final CategoryRepository categoryRepository;
    private final CategoryMapper categoryMapper;

    public CategoryServiceImpl(CategoryRepository categoryRepository, CategoryMapper categoryMapper) {
        super(categoryRepository, categoryMapper);
        this.categoryRepository = categoryRepository;
        this.categoryMapper = categoryMapper;
    }

    @Override
    public List<CategoryTreeResponse> getTree() {
        return categoryRepository.findAllByParentIsNull().stream().map(categoryMapper::toTree).toList();
    }

    @Override
    protected Specification<Category> toSpecification(CategoryFilter filter) {
        return new CategorySpecification(filter);
    }

    @Override
    protected EntityNotFoundException notFound(Long id) {
        return new CategoryNotFoundException(id);
    }

    @Override
    protected void validateCreate(CategoryRequest request) {
        if (categoryRepository.existsByName(request.name())) {
            throw duplicate(request);
        }
    }

    @Override
    protected void validateUpdate(Long id, CategoryRequest request) {
        if (Objects.equals(id, request.parentId())) {
            throw new InvalidRequestException("A category cannot be its own parent");
        }
        if (categoryRepository.existsByNameAndIdNot(request.name(), id)) {
            throw duplicate(request);
        }
    }

    @Override
    protected void beforeCreate(CategoryRequest request, Category entity) {
        entity.setParent(findParent(request.parentId()));
    }

    @Override
    protected void beforeUpdate(CategoryRequest request, Category entity) {
        entity.setParent(findParent(request.parentId()));
    }

    /** Deletes the category together with its direct subcategories. */
    @Override
    @Transactional
    public void delete(Long id) {
        Category category = findEntity(id);
        categoryRepository.deleteAll(category.getSubcategories());
        categoryRepository.delete(category);
        log.info("Category {} deleted", id);
    }

    private Category findParent(Long parentId) {
        return parentId == null ? null : findEntity(parentId);
    }

    private static DuplicateEntityException duplicate(CategoryRequest request) {
        return new DuplicateEntityException("Category '%s' already exists".formatted(request.name()));
    }
}
