package my.project.productservice.exception;

import jakarta.persistence.EntityNotFoundException;

public class BrandNotFoundException extends EntityNotFoundException {

    public BrandNotFoundException(Long id) {
        super("Brand %d not found".formatted(id));
    }
}
