package my.project.productservice.exception;

/**
 * Thrown when a product cannot be reserved because there is not enough stock.
 */
public class OutOfStockException extends RuntimeException {

    public OutOfStockException(String message) {
        super(message);
    }
}
