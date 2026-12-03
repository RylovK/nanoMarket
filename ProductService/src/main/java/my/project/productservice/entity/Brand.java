package my.project.productservice.entity;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.Setter;

@Entity @Getter @Setter
public class Brand extends BaseEntity {

    @Column(nullable = false, unique = true)
    private String brandName;

    private String logoUrl;
}
