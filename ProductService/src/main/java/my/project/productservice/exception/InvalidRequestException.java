package my.project.productservice.exception;

/**
 * The request is well-formed but breaks a business rule (e.g. a category set as its own parent).
 */
public class InvalidRequestException extends RuntimeException {

    public InvalidRequestException(String message) {
        super(message);
    }
}
