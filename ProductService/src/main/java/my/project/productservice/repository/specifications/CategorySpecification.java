package my.project.productservice.repository.specifications;

import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.CriteriaQuery;
import jakarta.persistence.criteria.Predicate;
import jakarta.persistence.criteria.Root;
import my.project.productservice.dto.CategoryFilter;
import my.project.productservice.entity.Category;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.List;

/**
 * Translates a {@link CategoryFilter} into a JPA predicate: every non-null criterion is added with AND.
 */
public class CategorySpecification implements Specification<Category> {

    private final CategoryFilter filter;

    public CategorySpecification(CategoryFilter filter) {
        this.filter = filter;
    }

    @Override
    public Predicate toPredicate(Root<Category> root, CriteriaQuery<?> query, CriteriaBuilder cb) {
        List<Predicate> predicates = new ArrayList<>();
        if (StringUtils.hasText(filter.name())) {
            predicates.add(SpecificationUtils.containsIgnoreCase(cb, root.get("name"), filter.name()));
        }
        if (filter.parentId() != null) {
            predicates.add(cb.equal(root.get("parent").get("id"), filter.parentId()));
        }
        return cb.and(predicates.toArray(Predicate[]::new));
    }
}
