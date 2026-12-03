package my.project.productservice.mapper;

import my.project.productservice.crud.CrudMapper;
import my.project.productservice.crud.CrudMapperConfig;
import my.project.productservice.dto.ProductRequest;
import my.project.productservice.dto.ProductResponse;
import my.project.productservice.entity.Product;
import my.project.productservice.entity.ProductImage;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;
import org.mapstruct.MappingTarget;

/**
 * Category and brand are resolved from their ids by the service; images are uploaded separately.
 */
@Mapper(config = CrudMapperConfig.class, uses = {CategoryMapper.class, BrandMapper.class})
public interface ProductMapper extends CrudMapper<Product, ProductRequest, ProductRequest, ProductResponse> {

    @Override
    @Mapping(target = "category", ignore = true)
    @Mapping(target = "brand", ignore = true)
    @Mapping(target = "images", ignore = true)
    Product toEntity(ProductRequest request);

    @Override
    @Mapping(target = "category", ignore = true)
    @Mapping(target = "brand", ignore = true)
    @Mapping(target = "images", ignore = true)
    void update(ProductRequest request, @MappingTarget Product entity);

    default String toImageUrl(ProductImage image) {
        return image.getImageUrl();
    }
}
