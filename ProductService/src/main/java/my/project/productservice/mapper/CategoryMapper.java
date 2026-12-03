package my.project.productservice.mapper;

import my.project.productservice.crud.CrudMapper;
import my.project.productservice.crud.CrudMapperConfig;
import my.project.productservice.dto.CategoryRequest;
import my.project.productservice.dto.CategoryResponse;
import my.project.productservice.dto.CategoryTreeResponse;
import my.project.productservice.entity.Category;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;
import org.mapstruct.MappingTarget;

/**
 * The parent is resolved from {@code parentId} by the service; subcategories are managed by Hibernate
 * through {@code parent} (the inverse side), so both are ignored when mapping a request.
 */
@Mapper(config = CrudMapperConfig.class)
public interface CategoryMapper extends CrudMapper<Category, CategoryRequest, CategoryRequest, CategoryResponse> {

    @Override
    @Mapping(target = "parent", ignore = true)
    @Mapping(target = "subcategories", ignore = true)
    Category toEntity(CategoryRequest request);

    @Override
    @Mapping(target = "parent", ignore = true)
    @Mapping(target = "subcategories", ignore = true)
    void update(CategoryRequest request, @MappingTarget Category entity);

    @Override
    @Mapping(target = "parentId", source = "parent.id")
    CategoryResponse toResponse(Category entity);

    /** Recursively maps the category with all its subcategories. */
    CategoryTreeResponse toTree(Category category);
}
