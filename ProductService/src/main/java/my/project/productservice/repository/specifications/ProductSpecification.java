package my.project.productservice.repository.specifications;

import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.CriteriaQuery;
import jakarta.persistence.criteria.Predicate;
import jakarta.persistence.criteria.Root;
import my.project.productservice.dto.ProductFilter;
import my.project.productservice.entity.Product;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.List;

/**
 * Translates a {@link ProductFilter} into a JPA predicate: every non-null criterion is added with AND.
 */
public class ProductSpecification implements Specification<Product> {

    private final ProductFilter filter;

    public ProductSpecification(ProductFilter filter) {
        this.filter = filter;
    }

    @Override
    public Predicate toPredicate(Root<Product> root, CriteriaQuery<?> query, CriteriaBuilder cb) {
        List<Predicate> predicates = new ArrayList<>();
        if (StringUtils.hasText(filter.name())) {
            predicates.add(SpecificationUtils.containsIgnoreCase(cb, root.get("name"), filter.name()));
        }
        if (filter.categoryId() != null) {
            predicates.add(cb.equal(root.get("category").get("id"), filter.categoryId()));
        }
        if (filter.brandId() != null) {
            predicates.add(cb.equal(root.get("brand").get("id"), filter.brandId()));
        }
        return cb.and(predicates.toArray(Predicate[]::new));
    }
}
