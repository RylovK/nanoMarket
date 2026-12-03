package my.project.productservice.entity;

import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class BaseEntityEqualityTest {

    @Test
    void newEntitiesWithoutIdAreEqualOnlyToThemselves() {
        Brand first = new Brand();
        Brand second = new Brand();

        assertThat(first).isEqualTo(first);
        assertThat(first).isNotEqualTo(second);
    }

    @Test
    void entitiesWithSameIdAndClassAreEqual() {
        Brand first = brand(1L, "Samsung");
        Brand second = brand(1L, "Renamed");

        assertThat(first).isEqualTo(second).hasSameHashCodeAs(second);
    }

    @Test
    void entitiesOfDifferentClassesWithSameIdAreNotEqual() {
        Category category = new Category();
        category.setId(1L);

        assertThat(brand(1L, "Samsung")).isNotEqualTo(category);
    }

    @Test
    void hashCodeIsDistributedById() {
        assertThat(brand(1L, "Samsung").hashCode()).isNotEqualTo(brand(2L, "Samsung").hashCode());
    }

    @Test
    void entityStaysInHashSetAfterFieldChange() {
        Brand brand = brand(1L, "Samsung");
        Set<Brand> set = new HashSet<>(Set.of(brand));

        brand.setBrandName("Renamed");

        assertThat(set).contains(brand);
    }

    private static Brand brand(Long id, String name) {
        Brand brand = new Brand();
        brand.setId(id);
        brand.setBrandName(name);
        return brand;
    }
}
