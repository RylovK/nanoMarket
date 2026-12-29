package my.project.orderservice.repository;

import my.project.orderservice.entity.OrderEntity;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.CrudRepository;
import org.springframework.data.repository.query.Param;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface OrderRepository extends CrudRepository<OrderEntity, UUID> {

    List<OrderEntity> findByCustomerId(Long customerId);

    @Query("select o from OrderEntity o left join fetch o.items where o.id = :id")
    Optional<OrderEntity> findWithItemsById(@Param("id") UUID id);

    /**
     * Finds the order for the saga even if it is DELETED. The query is native, because {@code @SQLRestriction} of the
     * entity hides deleted orders from all others, and the stock reserved for such an order still has to be released.
     */
    @Query(value = "select * from order_entity where id = :id", nativeQuery = true)
    Optional<OrderEntity> findByIdIncludingDeleted(@Param("id") UUID id);

    @Query("""
            select o.id from OrderEntity o
             where o.status = my.project.orderservice.entity.OrderEntity.Status.PENDING
               and o.createdAt < :createdBefore
             order by o.createdAt
            """)
    List<UUID> findPendingIdsCreatedBefore(@Param("createdBefore") LocalDateTime createdBefore);
}
