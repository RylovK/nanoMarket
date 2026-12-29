package my.project.productservice.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.Hibernate;

import java.time.LocalDateTime;
import java.util.Objects;
import java.util.UUID;

/**
 * A Kafka message that has already been handled. Kafka may deliver a message more than once;
 * its {@code eventId} is stored in the same transaction as the changes the message caused.
 * <p>
 * Rows are written only by {@code ProcessedEventRepository.tryMarkProcessed}, so there are no setters.
 */
@Entity
@Table(name = "processed_events")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class ProcessedEvent {

    @Id
    @Column(name = "event_id", nullable = false, updatable = false)
    private UUID eventId;

    @Column(name = "processed_at", nullable = false, updatable = false)
    private LocalDateTime processedAt;

    /** Sees through Hibernate proxies without loading them, like {@link BaseEntity#equals}. */
    @Override
    public final boolean equals(Object o) {
        if (this == o) return true;
        if (o == null || Hibernate.getClassLazy(this) != Hibernate.getClassLazy(o)) return false;
        ProcessedEvent other = (ProcessedEvent) o;
        return getEventId() != null && getEventId().equals(other.getEventId());
    }

    @Override
    public final int hashCode() {
        return Objects.hashCode(getEventId());
    }
}
