package my.project.orderservice.entity;

import jakarta.persistence.CascadeType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.OneToMany;
import jakarta.persistence.Version;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import my.project.orderservice.exception.OrderStatusConflictException;
import org.hibernate.annotations.SQLRestriction;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

/**
 * An order and its state machine. The status has no setter: it changes only through the transition methods,
 * and each of them returns a {@link Transition} that tells the saga what the other services have to know.
 * <pre>
 * PENDING ──► CONFIRMED ──► PROCESSING ──► SHIPPED ──► DELIVERED
 *    └────────────┴──────────────┴──► CANCELLED / DELETED
 * </pre>
 */
@Entity
@Getter @Setter @NoArgsConstructor
@SQLRestriction("status <> 'DELETED'")
public class OrderEntity extends BaseEntity {

    private static final int FAILURE_REASON_LENGTH = 255;

    /** Two concurrent changes (e.g. a cancellation and a reply of the saga) cannot overwrite each other. */
    @Version
    @Column(name = "version", nullable = false)
    @Setter(AccessLevel.NONE)
    private Long version;

    @Column(nullable = false)
    private Long customerId;

    @OneToMany(mappedBy = "order", cascade = CascadeType.ALL, orphanRemoval = true, fetch = FetchType.LAZY)
    private List<OrderItem> items = new ArrayList<>();

    @Column(nullable = false)
    private BigDecimal total = BigDecimal.ZERO;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false)
    @Setter(AccessLevel.NONE)
    private Status status = Status.PENDING;

    /** Why the order was cancelled. */
    @Column(name = "failure_reason", length = FAILURE_REASON_LENGTH)
    @Setter(AccessLevel.NONE)
    private String failureReason;

    public OrderEntity(Long customerId) {
        this.customerId = customerId;
    }

    /** The stock is reserved. */
    public Transition confirm() {
        return switch (status) {
            case PENDING -> {
                status = Status.CONFIRMED;
                yield Transition.CONFIRMED;
            }
            case CONFIRMED, PROCESSING, SHIPPED, DELIVERED -> Transition.NONE;
            case CANCELLED, DELETED -> Transition.RESERVED_TOO_LATE;
        };
    }

    /**
     * Cancels the order on request.
     *
     * @throws OrderStatusConflictException if the order has already been shipped
     */
    public Transition cancel(String reason) {
        return status == Status.CANCELLED ? Transition.NONE : stop(Status.CANCELLED, reason);
    }

    /**
     * Cancels the order only if the saga has not finished yet: the reservation failed or timed out.
     * Any other status means that such an answer came too late and changes nothing.
     */
    public Transition cancelPending(String reason) {
        return status == Status.PENDING ? stop(Status.CANCELLED, reason) : Transition.NONE;
    }

    /**
     * Hides the order; an active one is cancelled at the same time.
     *
     * @throws OrderStatusConflictException if the order has been shipped
     */
    public Transition delete(String reason) {
        if (status == Status.CANCELLED) {
            // the other services know about the cancellation already
            status = Status.DELETED;
            return Transition.NONE;
        }
        return stop(Status.DELETED, reason);
    }

    /**
     * Moves a confirmed order one step further: PROCESSING, SHIPPED, DELIVERED. The current status is a no-op.
     *
     * @throws OrderStatusConflictException for any other step, e.g. PENDING → CONFIRMED, which belongs to the saga
     */
    public Transition advanceTo(Status next) {
        boolean allowed = next == status || switch (status) {
            case CONFIRMED -> next == Status.PROCESSING;
            case PROCESSING -> next == Status.SHIPPED;
            case SHIPPED -> next == Status.DELIVERED;
            case PENDING, DELIVERED, CANCELLED, DELETED -> false;
        };
        if (!allowed) {
            throw new OrderStatusConflictException(getId(), status, next);
        }
        status = next;
        return Transition.NONE;
    }

    private Transition stop(Status target, String reason) {
        Transition transition = switch (status) {
            case PENDING -> Transition.PENDING_CANCELLED;
            case CONFIRMED, PROCESSING -> Transition.RESERVED_CANCELLED;
            case SHIPPED, DELIVERED, CANCELLED, DELETED ->
                    throw new OrderStatusConflictException(getId(), status, target);
        };
        status = target;
        failureReason = reason.length() > FAILURE_REASON_LENGTH ? reason.substring(0, FAILURE_REASON_LENGTH) : reason;
        return transition;
    }

    public enum Status {
        /** waits for the stock reservation */
        PENDING,
        /** the stock is reserved */
        CONFIRMED,
        PROCESSING,
        SHIPPED,
        DELIVERED,
        CANCELLED,
        DELETED
    }

    /** What a transition means for the other services. */
    public enum Transition {
        /** nothing to tell */
        NONE,
        CONFIRMED,
        /** cancelled before the reservation was answered: if it succeeds later, see {@link #RESERVED_TOO_LATE} */
        PENDING_CANCELLED,
        /** cancelled with the stock reserved: it must be released */
        RESERVED_CANCELLED,
        /** the stock was reserved for an order that is already cancelled: it must be released */
        RESERVED_TOO_LATE
    }
}
