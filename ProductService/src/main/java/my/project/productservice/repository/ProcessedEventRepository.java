package my.project.productservice.repository;

import my.project.productservice.entity.ProcessedEvent;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.UUID;

public interface ProcessedEventRepository extends JpaRepository<ProcessedEvent, UUID> {

    /**
     * Atomically marks the message as processed.
     * <p>
     * {@code ON CONFLICT DO NOTHING} instead of a unique constraint error, which would abort the Postgres transaction.
     * If another transaction is handling the same message right now, the statement waits for its outcome.
     *
     * @return 1 on the first processing, 0 if the message is a duplicate
     */
    @Modifying
    @Query(value = """
            INSERT INTO processed_events (event_id, processed_at)
            VALUES (:eventId, CURRENT_TIMESTAMP)
            ON CONFLICT (event_id) DO NOTHING
            """, nativeQuery = true)
    int tryMarkProcessed(@Param("eventId") UUID eventId);
}
