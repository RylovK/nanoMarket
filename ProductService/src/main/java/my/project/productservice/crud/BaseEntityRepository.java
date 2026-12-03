package my.project.productservice.crud;

import my.project.productservice.entity.BaseEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.repository.NoRepositoryBean;

/**
 * Repository of an entity managed by {@link AbstractEntityService}: CRUD plus filtering by {@code Specification}.
 *
 * @param <E> entity type
 */
@NoRepositoryBean
public interface BaseEntityRepository<E extends BaseEntity> extends JpaRepository<E, Long>, JpaSpecificationExecutor<E> {
}
