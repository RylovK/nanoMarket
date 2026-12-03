package my.project.productservice.mapper;

import my.project.productservice.crud.CrudMapper;
import my.project.productservice.crud.CrudMapperConfig;
import my.project.productservice.dto.BrandRequest;
import my.project.productservice.dto.BrandResponse;
import my.project.productservice.entity.Brand;
import org.mapstruct.Mapper;

@Mapper(config = CrudMapperConfig.class)
public interface BrandMapper extends CrudMapper<Brand, BrandRequest, BrandRequest, BrandResponse> {
}
