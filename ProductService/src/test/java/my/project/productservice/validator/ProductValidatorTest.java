package my.project.productservice.validator;

import my.project.productservice.dto.ProductRequest;
import my.project.productservice.exception.DuplicateEntityException;
import my.project.productservice.repository.ProductRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ProductValidatorTest {

    private static final ProductRequest REQUEST =
            new ProductRequest("Galaxy", "Samsung smartphone", BigDecimal.TEN, 1, 1L, 1L);

    @Mock
    private ProductRepository productRepository;

    @InjectMocks
    private ProductValidator validator;

    @Test
    void createWithSameNameAndDescriptionIsRejected() {
        when(productRepository.existsByNameAndDescription("Galaxy", "Samsung smartphone")).thenReturn(true);

        assertThatThrownBy(() -> validator.validateCreate(REQUEST)).isInstanceOf(DuplicateEntityException.class);
    }

    @Test
    void createOfUniqueProductIsAccepted() {
        when(productRepository.existsByNameAndDescription("Galaxy", "Samsung smartphone")).thenReturn(false);

        assertThatCode(() -> validator.validateCreate(REQUEST)).doesNotThrowAnyException();
    }

    @Test
    void updateToDuplicateOfAnotherProductIsRejected() {
        when(productRepository.existsByNameAndDescriptionAndIdNot("Galaxy", "Samsung smartphone", 3L)).thenReturn(true);

        assertThatThrownBy(() -> validator.validateUpdate(3L, REQUEST)).isInstanceOf(DuplicateEntityException.class);
    }
}
