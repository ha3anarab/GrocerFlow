package com.hassan.GrocerFlow.catalog.internal;

import com.hassan.GrocerFlow.shared.AuditableEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import java.math.BigDecimal;
import java.util.Objects;
import lombok.AccessLevel;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;

@Entity
@Table(name = "products")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class Product extends AuditableEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "category_id", nullable = false)
    private Category category;

    @Column(nullable = false, unique = true, length = 50)
    private String sku;

    @Column(nullable = false, length = 200)
    private String name;

    @Column(length = 500)
    private String description;

    @Column(name = "unit_price", nullable = false, precision = 10, scale = 2)
    private BigDecimal unitPrice;

    @Column(name = "is_active", nullable = false)
    private boolean active = true;

    @Builder
    private Product(Category category, String sku, String name, String description, BigDecimal unitPrice) {
        changeCategory(category);
        changeSku(sku);
        updateDetails(name, description);
        changePrice(unitPrice);
        this.active = true;
    }

    void changeCategory(Category category) {
        this.category = Objects.requireNonNull(category, "Category must not be null");
    }

    void changeSku(String sku) {
        if (sku == null || sku.isBlank()) {
            throw new IllegalArgumentException("Product SKU must not be blank");
        }
        this.sku = sku;
    }

    void updateDetails(String name, String description) {
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("Product name must not be blank");
        }
        this.name = name;
        this.description = description;
    }

    void changePrice(BigDecimal unitPrice) {
        if (unitPrice == null || unitPrice.signum() < 0) {
            throw new IllegalArgumentException("Product unitPrice must be non-null and >= 0");
        }
        this.unitPrice = unitPrice;
    }

    void deactivate() {
        this.active = false;
    }

    void activate() {
        this.active = true;
    }
}
