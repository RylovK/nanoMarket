package my.project.productservice.crud;

/**
 * Business validation of CRUD requests (uniqueness, consistency rules), one bean per entity.
 * <p>
 * Called by {@link AbstractEntityService} before the entity is changed: the checks run queries,
 * and a query would auto-flush an already modified entity into a unique constraint violation.
 * A violation is reported by an exception, e.g. {@code DuplicateEntityException} (409)
 * or {@code InvalidRequestException} (400).
 *
 * @param <C> create request
 * @param <U> update request
 */
public interface EntityValidator<C, U> {

    default void validateCreate(C request) {
    }

    /**
     * @param id the entity being updated, e.g. to exclude it from a uniqueness check
     */
    default void validateUpdate(Long id, U request) {
    }
}
