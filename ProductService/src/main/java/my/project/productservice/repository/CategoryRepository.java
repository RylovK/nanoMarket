package my.project.productservice.repository;

import my.project.productservice.crud.BaseEntityRepository;
import my.project.productservice.entity.Category;
import org.springframework.data.jpa.repository.EntityGraph;

import java.util.List;

public interface CategoryRepository extends BaseEntityRepository<Category> {

    @EntityGraph(type = EntityGraph.EntityGraphType.FETCH, attributePaths = "subcategories")
    List<Category> findAllByParentIsNull();

    boolean existsByName(String name);

    boolean existsByNameAndIdNot(String name, Long id);
}
