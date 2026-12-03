package my.project.productservice.exception;

import java.util.Set;
import java.util.TreeSet;

/**
 * The client asked to sort by a property that is not in the whitelist of the resource.
 */
public class InvalidSortException extends RuntimeException {

    public InvalidSortException(String property, Set<String> allowed) {
        super("Cannot sort by '%s', allowed properties: %s".formatted(property, String.join(", ", new TreeSet<>(allowed))));
    }
}
