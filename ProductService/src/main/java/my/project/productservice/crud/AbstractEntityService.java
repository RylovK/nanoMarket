package my.project.productservice.crud;

import my.project.productservice.entity.BaseEntity;
import my.project.productservice.exception.EntityNotFoundException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.transaction.annotation.Transactional;

/**
 * Common CRUD implementation (template method): subclasses provide the filter {@link Specification}
 * and, if needed, hooks for resolving references. A missing id gives {@link EntityNotFoundException}
 * named after the entity class passed to the constructor.
 * <p>
 * Order of a write operation: {@link EntityValidator} (before the entity is touched) → mapping → {@code before*} → save.
 *
 * @param <E> entity
 * @param <C> create request
 * @param <U> update request
 * @param <R> response
 * @param <F> filter
 */
@Transactional(readOnly = true)
public abstract class AbstractEntityService<E extends BaseEntity, C, U, R, F> implements BaseEntityService<C, U, R, F> {

    protected final Class<E> entityType;
    protected final BaseEntityRepository<E> repository;
    protected final CrudMapper<E, C, U, R> mapper;
    protected final EntityValidator<C, U> validator;

    protected AbstractEntityService(Class<E> entityType, BaseEntityRepository<E> repository,
                                    CrudMapper<E, C, U, R> mapper, EntityValidator<C, U> validator) {
        this.entityType = entityType;
        this.repository = repository;
        this.mapper = mapper;
        this.validator = validator;
    }

    /** Translates the filter into a query predicate. */
    protected abstract Specification<E> toSpecification(F filter);

    /** Exception for a missing entity of this service's type. */
    protected EntityNotFoundException notFound(Long id) {
        return new EntityNotFoundException(entityType, id);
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
        validator.validateCreate(request);
        E entity = mapper.toEntity(request);
        beforeCreate(request, entity);
        return mapper.toResponse(repository.save(entity));
    }

    @Override
    @Transactional
    public R update(Long id, U request) {
        E entity = findEntity(id);
        validator.validateUpdate(id, request);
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
