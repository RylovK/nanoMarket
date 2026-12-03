package my.project.orderservice.exception;

public class EmptyCartException extends RuntimeException {

    public EmptyCartException(Long customerId) {
        super("Cart of customer %d is empty".formatted(customerId));
    }
}
