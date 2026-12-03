package my.project.productservice.crud;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;

/**
 * CRUD contract used by {@link AbstractCrudController}.
 * Operations on a missing id throw {@link my.project.productservice.exception.EntityNotFoundException} (404).
 *
 * @param <C> create request
 * @param <U> update request
 * @param <R> response
 * @param <F> filter
 */
public interface BaseEntityService<C, U, R, F> {

    Page<R> findAll(F filter, Pageable pageable);

    R getById(Long id);

    R create(C request);

    R update(Long id, U request);

    void delete(Long id);
}
