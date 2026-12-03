package my.project.productservice.exception;

/**
 * An entity with the same unique value (e.g. brand name) already exists.
 */
public class DuplicateEntityException extends RuntimeException {

    public DuplicateEntityException(String message) {
        super(message);
    }
}
