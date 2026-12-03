package my.project.productservice.service;

import my.project.productservice.crud.BaseEntityService;
import my.project.productservice.dto.BrandFilter;
import my.project.productservice.dto.BrandRequest;
import my.project.productservice.dto.BrandResponse;

public interface BrandService extends BaseEntityService<BrandRequest, BrandRequest, BrandResponse, BrandFilter> {

    /**
     * Sets the logo of the brand.
     *
     * @param id         brand ID
     * @param urlToImage URL of the uploaded image
     * @return the updated brand
     */
    BrandResponse uploadImage(Long id, String urlToImage);
}
