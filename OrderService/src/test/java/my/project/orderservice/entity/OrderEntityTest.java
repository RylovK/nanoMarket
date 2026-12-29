package my.project.orderservice.entity;

import my.project.orderservice.entity.OrderEntity.Status;
import my.project.orderservice.entity.OrderEntity.Transition;
import my.project.orderservice.exception.OrderStatusConflictException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class OrderEntityTest {

    @Test
    void newOrderIsPending() {
        assertThat(new OrderEntity(1L).getStatus()).isEqualTo(Status.PENDING);
    }

    @ParameterizedTest
    @CsvSource({
            "PENDING,    CONFIRMED,  CONFIRMED",
            "CONFIRMED,  CONFIRMED,  NONE",
            "PROCESSING, PROCESSING, NONE",
            "SHIPPED,    SHIPPED,    NONE",
            "DELIVERED,  DELIVERED,  NONE",
            "CANCELLED,  CANCELLED,  RESERVED_TOO_LATE",
            "DELETED,    DELETED,    RESERVED_TOO_LATE"
    })
    void confirms(Status from, Status to, Transition transition) {
        OrderEntity order = orderIn(from);

        assertThat(order.confirm()).isEqualTo(transition);
        assertThat(order.getStatus()).isEqualTo(to);
    }

    @ParameterizedTest
    @CsvSource({
            "PENDING,    PENDING_CANCELLED",
            "CONFIRMED,  RESERVED_CANCELLED",
            "PROCESSING, RESERVED_CANCELLED"
    })
    void cancelsAndDeletesActiveOrder(Status from, Transition transition) {
        OrderEntity cancelled = orderIn(from);
        OrderEntity deleted = orderIn(from);

        assertThat(cancelled.cancel("changed my mind")).isEqualTo(transition);
        assertThat(deleted.delete("changed my mind")).isEqualTo(transition);

        assertThat(cancelled.getStatus()).isEqualTo(Status.CANCELLED);
        assertThat(cancelled.getFailureReason()).isEqualTo("changed my mind");
        assertThat(deleted.getStatus()).isEqualTo(Status.DELETED);
        assertThat(deleted.getFailureReason()).isEqualTo("changed my mind");
    }

    @Test
    void cancelledOrderIsCancelledOnceAndCanBeDeletedSilently() {
        OrderEntity order = new OrderEntity(1L);
        order.cancel("first");

        assertThat(order.cancel("second")).isEqualTo(Transition.NONE);
        assertThat(order.delete("third")).isEqualTo(Transition.NONE);

        assertThat(order.getStatus()).isEqualTo(Status.DELETED);
        assertThat(order.getFailureReason()).isEqualTo("first");
    }

    @ParameterizedTest
    @EnumSource(names = {"SHIPPED", "DELIVERED"})
    void shippedOrderCannotBeCancelledOrDeleted(Status status) {
        OrderEntity order = orderIn(status);

        assertThatThrownBy(() -> order.cancel("too late")).isInstanceOf(OrderStatusConflictException.class);
        assertThatThrownBy(() -> order.delete("too late")).isInstanceOf(OrderStatusConflictException.class);

        assertThat(order.getStatus()).isEqualTo(status);
        assertThat(order.getFailureReason()).isNull();
    }

    @ParameterizedTest
    @EnumSource
    void failedReservationCancelsOnlyPendingOrder(Status status) {
        OrderEntity order = orderIn(status);

        Transition transition = order.cancelPending("Not enough stock");

        boolean pending = status == Status.PENDING;
        assertThat(transition).isEqualTo(pending ? Transition.PENDING_CANCELLED : Transition.NONE);
        assertThat(order.getStatus()).isEqualTo(pending ? Status.CANCELLED : status);
    }

    @Test
    void longFailureReasonIsCutToTheColumnLength() {
        OrderEntity order = new OrderEntity(1L);

        order.cancelPending("x".repeat(300));

        assertThat(order.getFailureReason()).hasSize(255);
    }

    @ParameterizedTest
    @EnumSource
    void advancesOnlyOneStepAndNeverPastTheSaga(Status from) {
        Status allowed = switch (from) {
            case CONFIRMED -> Status.PROCESSING;
            case PROCESSING -> Status.SHIPPED;
            case SHIPPED -> Status.DELIVERED;
            default -> null;
        };
        for (Status next : Status.values()) {
            OrderEntity order = orderIn(from);
            if (next == from || next == allowed) {
                assertThat(order.advanceTo(next)).isEqualTo(Transition.NONE);
                assertThat(order.getStatus()).isEqualTo(next);
            } else {
                assertThatThrownBy(() -> order.advanceTo(next)).as("%s -> %s", from, next)
                        .isInstanceOf(OrderStatusConflictException.class);
                assertThat(order.getStatus()).isEqualTo(from);
            }
        }
    }

    /** Leads a new order to the status through the regular transitions. */
    private static OrderEntity orderIn(Status status) {
        OrderEntity order = new OrderEntity(1L);
        switch (status) {
            case PENDING -> { }
            case CANCELLED -> order.cancel("test");
            case DELETED -> order.delete("test");
            case CONFIRMED, PROCESSING, SHIPPED, DELIVERED -> {
                order.confirm();
                for (Status next : new Status[]{Status.PROCESSING, Status.SHIPPED, Status.DELIVERED}) {
                    if (next.compareTo(status) <= 0) {
                        order.advanceTo(next);
                    }
                }
            }
        }
        return order;
    }
}
