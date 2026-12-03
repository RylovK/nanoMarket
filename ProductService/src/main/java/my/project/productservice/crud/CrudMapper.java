package my.project.productservice.crud;

import org.mapstruct.MappingTarget;

/**
 * Mapping between an entity and its CRUD DTOs. Implemented by MapStruct mappers
 * declared with {@code @Mapper(config = CrudMapperConfig.class)}.
 *
 * @param <E> entity
 * @param <C> create request
 * @param <U> update request
 * @param <R> response
 */
public interface CrudMapper<E, C, U, R> {

    E toEntity(C request);

    void update(U request, @MappingTarget E entity);

    R toResponse(E entity);
}
