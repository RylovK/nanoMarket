package my.project.productservice.repository.specifications;

import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.CriteriaQuery;
import jakarta.persistence.criteria.Predicate;
import jakarta.persistence.criteria.Root;
import my.project.productservice.dto.BrandFilter;
import my.project.productservice.entity.Brand;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.util.StringUtils;

/**
 * Translates a {@link BrandFilter} into a JPA predicate.
 */
public class BrandSpecification implements Specification<Brand> {

    private final BrandFilter filter;

    public BrandSpecification(BrandFilter filter) {
        this.filter = filter;
    }

    @Override
    public Predicate toPredicate(Root<Brand> root, CriteriaQuery<?> query, CriteriaBuilder cb) {
        if (StringUtils.hasText(filter.name())) {
            return SpecificationUtils.containsIgnoreCase(cb, root.get("brandName"), filter.name());
        }
        return cb.conjunction();
    }
}
