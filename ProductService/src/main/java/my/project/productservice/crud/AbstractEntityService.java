package my.project.productservice.crud;

import jakarta.persistence.EntityNotFoundException;
import my.project.productservice.entity.BaseEntity;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.transaction.annotation.Transactional;

/**
 * Common CRUD implementation (template method): subclasses provide the filter {@link Specification},
 * the "not found" exception and, if needed, hooks for validation and resolving references.
 * <p>
 * Order of a write operation: {@code validate*} (before the entity is touched) → mapping → {@code before*} → save.
 * Uniqueness checks belong in {@code validate*}: they run queries, and a query would auto-flush an already
 * modified entity into a unique constraint violation.
 *
 * @param <E> entity
 * @param <C> create request
 * @param <U> update request
 * @param <R> response
 * @param <F> filter
 */
@Transactional(readOnly = true)
public abstract class AbstractEntityService<E extends BaseEntity, C, U, R, F> implements BaseEntityService<C, U, R, F> {

    protected final BaseEntityRepository<E> repository;
    protected final CrudMapper<E, C, U, R> mapper;

    protected AbstractEntityService(BaseEntityRepository<E> repository, CrudMapper<E, C, U, R> mapper) {
        this.repository = repository;
        this.mapper = mapper;
    }

    /** Translates the filter into a query predicate. */
    protected abstract Specification<E> toSpecification(F filter);

    /** Exception thrown when there is no entity with the given id. */
    protected abstract EntityNotFoundException notFound(Long id);

    /** Checks the request before a new entity is created (e.g. uniqueness). */
    protected void validateCreate(C request) {
    }

    /** Checks the request before the entity {@code id} is updated (e.g. uniqueness among other entities). */
    protected void validateUpdate(Long id, U request) {
    }

    /** Completes a freshly mapped entity before it is saved (e.g. sets references by id). */
    protected void beforeCreate(C request, E entity) {
    }

    /** Completes an updated entity before it is saved (e.g. sets references by id). */
    protected void beforeUpdate(U request, E entity) {
    }

    @Override
    public Page<R> findAll(F filter, Pageable pageable) {
        return repository.findAll(toSpecification(filter), pageable).map(mapper::toResponse);
    }

    @Override
    public R getById(Long id) {
        return mapper.toResponse(findEntity(id));
    }

    @Override
    @Transactional
    public R create(C request) {
        validateCreate(request);
        E entity = mapper.toEntity(request);
        beforeCreate(request, entity);
        return mapper.toResponse(repository.save(entity));
    }

    @Override
    @Transactional
    public R update(Long id, U request) {
        E entity = findEntity(id);
        validateUpdate(id, request);
        mapper.update(request, entity);
        beforeUpdate(request, entity);
        return mapper.toResponse(repository.save(entity));
    }

    @Override
    @Transactional
    public void delete(Long id) {
        repository.delete(findEntity(id));
    }

    protected E findEntity(Long id) {
        return repository.findById(id).orElseThrow(() -> notFound(id));
    }
}
