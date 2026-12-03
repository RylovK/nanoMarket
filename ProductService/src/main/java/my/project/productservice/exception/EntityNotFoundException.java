package my.project.productservice.exception;

/**
 * There is no entity of the given type with the given id (404).
 * <p>
 * Deliberately not {@link jakarta.persistence.EntityNotFoundException}: Hibernate throws that one for broken
 * lazy references, which is a server error rather than a missing resource.
 */
public class EntityNotFoundException extends RuntimeException {

    public EntityNotFoundException(Class<?> entityType, Object id) {
        super("%s %s not found".formatted(entityType.getSimpleName(), id));
    }
}
