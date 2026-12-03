package my.project.productservice.entity;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.Setter;
import org.hibernate.Hibernate;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.UpdateTimestamp;

import java.time.LocalDateTime;
import java.util.Objects;

@MappedSuperclass
@Getter @Setter
public abstract class BaseEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @CreationTimestamp
    @Column(updatable = false)
    private LocalDateTime createdAt;

    @UpdateTimestamp
    private LocalDateTime updatedAt;

    /**
     * Entities are equal when they are of the same class and have the same id.
     * <ul>
     *   <li>a new entity (id is {@code null}) is equal only to itself;</li>
     *   <li>{@link Hibernate#getClassLazy} sees through Hibernate proxies without loading them.</li>
     * </ul>
     * hashCode is based on the id, so persisted entities are spread over hash buckets.
     * Caveat: a new entity gets its id on persist and its hashCode changes then, so do not keep
     * new entities in a {@code HashSet}/{@code HashMap} across a persist (add them after saving).
     */
    @Override
    public final boolean equals(Object o) {
        if (this == o) return true;
        if (o == null || Hibernate.getClassLazy(this) != Hibernate.getClassLazy(o)) return false;
        BaseEntity other = (BaseEntity) o;
        return getId() != null && getId().equals(other.getId());
    }

    @Override
    public final int hashCode() {
        return Objects.hashCode(getId());
    }
}
