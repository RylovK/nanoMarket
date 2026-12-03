package my.project.orderservice.exception;

public class InsufficientStockException extends RuntimeException {

    public InsufficientStockException(Long productId, int requested, int available) {
        this("Not enough stock for product %d: requested %d, available %d".formatted(productId, requested, available));
    }

    public InsufficientStockException(String message) {
        super(message);
    }
}
