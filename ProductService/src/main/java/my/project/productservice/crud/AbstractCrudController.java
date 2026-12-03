package my.project.productservice.crud;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import jakarta.validation.Valid;
import my.project.productservice.exception.InvalidSortException;
import org.springdoc.core.annotations.ParameterObject;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;

import java.util.Set;

/**
 * Generic REST CRUD endpoints. A subclass adds {@code @RestController}, {@code @RequestMapping("/api/v1/<resources>")},
 * passes its service to the constructor and lists the properties a client may sort by.
 * <p>
 * Generic parameters ({@code F filter}, {@code C request}) are resolved by Spring MVC against the concrete controller class.
 *
 * @param <C> create request
 * @param <U> update request
 * @param <R> response
 * @param <F> filter, bound from query parameters
 */
public abstract class AbstractCrudController<C, U, R, F> {

    protected final BaseEntityService<C, U, R, F> service;

    protected AbstractCrudController(BaseEntityService<C, U, R, F> service) {
        this.service = service;
    }

    /** Properties a client may sort by: anything else could expose internal paths or fail in the database. */
    protected abstract Set<String> sortableProperties();

    @GetMapping
    @Operation(summary = "Get a page of resources",
            description = "Optional filter criteria and pagination: page (from 0), size (max 100), sort=property,direction")
    public Page<R> getAll(@ParameterObject F filter, @ParameterObject Pageable pageable) {
        validateSort(pageable.getSort());
        return service.findAll(filter, pageable);
    }

    @GetMapping("/{id}")
    @Operation(summary = "Get a resource by ID")
    public R getById(@PathVariable @Parameter(description = "Resource ID") Long id) {
        return service.getById(id);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Create a resource")
    public R create(@RequestBody @Valid C request) {
        return service.create(request);
    }

    @PutMapping("/{id}")
    @Operation(summary = "Update a resource")
    public R update(@PathVariable @Parameter(description = "Resource ID") Long id, @RequestBody @Valid U request) {
        return service.update(id, request);
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(summary = "Delete a resource")
    public void delete(@PathVariable @Parameter(description = "Resource ID") Long id) {
        service.delete(id);
    }

    private void validateSort(Sort sort) {
        Set<String> allowed = sortableProperties();
        for (Sort.Order order : sort) {
            if (!allowed.contains(order.getProperty())) {
                throw new InvalidSortException(order.getProperty(), allowed);
            }
        }
    }
}
