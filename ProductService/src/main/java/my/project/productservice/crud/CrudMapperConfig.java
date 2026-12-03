package my.project.productservice.crud;

import my.project.productservice.entity.BaseEntity;
import org.mapstruct.MapperConfig;
import org.mapstruct.Mapping;
import org.mapstruct.MappingInheritanceStrategy;
import org.mapstruct.MappingTarget;
import org.mapstruct.ReportingPolicy;

/**
 * Shared MapStruct configuration of CRUD mappers.
 * <p>
 * Every mapping method whose target is a {@link BaseEntity} inherits the ignores below, so technical fields
 * ({@code id}, timestamps) are never taken from a request: they are assigned by the database and Hibernate.
 * Unmapped target properties fail the build, so a new entity field cannot be forgotten silently.
 */
@MapperConfig(
        componentModel = "spring",
        unmappedTargetPolicy = ReportingPolicy.ERROR,
        mappingInheritanceStrategy = MappingInheritanceStrategy.AUTO_INHERIT_FROM_CONFIG
)
public interface CrudMapperConfig {

    @Mapping(target = "id", ignore = true)
    @Mapping(target = "createdAt", ignore = true)
    @Mapping(target = "updatedAt", ignore = true)
    void toBaseEntity(Object request, @MappingTarget BaseEntity entity);
}
