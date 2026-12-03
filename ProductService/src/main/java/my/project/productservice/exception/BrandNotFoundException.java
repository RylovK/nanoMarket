package my.project.productservice.exception;

import jakarta.persistence.EntityNotFoundException;

public class BrandNotFoundException extends EntityNotFoundException {

    public BrandNotFoundException() {
        super("Brand not found");
    }
}
