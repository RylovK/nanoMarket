package my.project.productservice.repository;

import my.project.productservice.crud.BaseEntityRepository;
import my.project.productservice.dto.ProductAvailabilityDTO;
import my.project.productservice.entity.Product;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;

public interface ProductRepository extends BaseEntityRepository<Product> {

    boolean existsByNameAndDescription(String name, String description);

    boolean existsByNameAndDescriptionAndIdNot(String name, String description, Long id);

    Optional<ProductAvailabilityDTO> findAvailabilityById(Long id);

    /**
     * Atomically takes {@code quantity} items of the product from the stock.
     * <p>
     * Check and update happen in one SQL statement, so two concurrent orders cannot both pass the check
     * and oversell the stock (the "read, compare, save" variant has this race).
     *
     * @return 1 if the stock was decreased, 0 if the product does not exist or there is not enough stock
     */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("""
            update Product p
               set p.quantity = p.quantity - :quantity,
                   p.updatedAt = local datetime
             where p.id = :id and p.quantity >= :quantity
            """)
    int decreaseStock(@Param("id") Long id, @Param("quantity") int quantity);

    /**
     * Atomically returns {@code quantity} items of the product to the stock.
     *
     * @return 1 if the stock was increased, 0 if the product does not exist
     */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("""
            update Product p
               set p.quantity = p.quantity + :quantity,
                   p.updatedAt = local datetime
             where p.id = :id
            """)
    int increaseStock(@Param("id") Long id, @Param("quantity") int quantity);
}
