package my.project.productservice.repository;

import my.project.productservice.crud.BaseEntityRepository;
import my.project.productservice.entity.Brand;

public interface BrandRepository extends BaseEntityRepository<Brand> {

    boolean existsByBrandName(String brandName);

    boolean existsByBrandNameAndIdNot(String brandName, Long id);
}
