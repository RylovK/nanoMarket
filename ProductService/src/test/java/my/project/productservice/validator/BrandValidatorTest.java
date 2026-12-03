package my.project.productservice.validator;

import my.project.productservice.dto.BrandRequest;
import my.project.productservice.exception.DuplicateEntityException;
import my.project.productservice.repository.BrandRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class BrandValidatorTest {

    private static final BrandRequest REQUEST = new BrandRequest("Samsung", null);

    @Mock
    private BrandRepository brandRepository;

    @InjectMocks
    private BrandValidator validator;

    @Test
    void createWithTakenNameIsRejected() {
        when(brandRepository.existsByBrandName("Samsung")).thenReturn(true);

        assertThatThrownBy(() -> validator.validateCreate(REQUEST))
                .isInstanceOf(DuplicateEntityException.class)
                .hasMessageContaining("Samsung");
    }

    @Test
    void createWithFreeNameIsAccepted() {
        when(brandRepository.existsByBrandName("Samsung")).thenReturn(false);

        assertThatCode(() -> validator.validateCreate(REQUEST)).doesNotThrowAnyException();
    }

    @Test
    void updateToNameOfAnotherBrandIsRejected() {
        when(brandRepository.existsByBrandNameAndIdNot("Samsung", 1L)).thenReturn(true);

        assertThatThrownBy(() -> validator.validateUpdate(1L, REQUEST)).isInstanceOf(DuplicateEntityException.class);
    }

    @Test
    void updateKeepingOwnNameIsAccepted() {
        when(brandRepository.existsByBrandNameAndIdNot("Samsung", 1L)).thenReturn(false);

        assertThatCode(() -> validator.validateUpdate(1L, REQUEST)).doesNotThrowAnyException();
    }
}
