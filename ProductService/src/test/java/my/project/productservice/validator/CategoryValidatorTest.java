package my.project.productservice.validator;

import my.project.productservice.dto.CategoryRequest;
import my.project.productservice.exception.DuplicateEntityException;
import my.project.productservice.exception.InvalidRequestException;
import my.project.productservice.repository.CategoryRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class CategoryValidatorTest {

    @Mock
    private CategoryRepository categoryRepository;

    @InjectMocks
    private CategoryValidator validator;

    @Test
    void createWithTakenNameIsRejected() {
        when(categoryRepository.existsByName("Phones")).thenReturn(true);

        assertThatThrownBy(() -> validator.validateCreate(request("Phones", null)))
                .isInstanceOf(DuplicateEntityException.class);
    }

    @Test
    void categoryCannotBeItsOwnParent() {
        assertThatThrownBy(() -> validator.validateUpdate(5L, request("Phones", 5L)))
                .isInstanceOf(InvalidRequestException.class);
        verifyNoInteractions(categoryRepository);
    }

    @Test
    void updateWithAnotherParentAndFreeNameIsAccepted() {
        when(categoryRepository.existsByNameAndIdNot("Phones", 5L)).thenReturn(false);

        assertThatCode(() -> validator.validateUpdate(5L, request("Phones", 1L))).doesNotThrowAnyException();
    }

    private static CategoryRequest request(String name, Long parentId) {
        return new CategoryRequest(name, "Some category description", parentId);
    }
}
