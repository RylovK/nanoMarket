package my.project.productservice.repository.specifications;

import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.Expression;
import jakarta.persistence.criteria.Predicate;

/**
 * Predicates shared by the filter specifications.
 */
final class SpecificationUtils {

    private static final char LIKE_ESCAPE = '!';

    private SpecificationUtils() {
    }

    /**
     * Case-insensitive "contains". Wildcards typed by the user ({@code %}, {@code _}) are searched literally.
     */
    static Predicate containsIgnoreCase(CriteriaBuilder cb, Expression<String> field, String value) {
        String escaped = value.trim().toLowerCase()
                .replace("!", "!!")
                .replace("%", "!%")
                .replace("_", "!_");
        return cb.like(cb.lower(field), "%" + escaped + "%", LIKE_ESCAPE);
    }
}
