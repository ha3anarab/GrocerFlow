package com.hassan.GrocerFlow.catalog.internal;

import java.math.BigDecimal;
import java.time.Instant;

public record ProductResponse(
    Long id,
    Long categoryId,
    String categoryName,
    String sku,
    String name,
    String description,
    BigDecimal unitPrice,
    boolean active,
    Instant createdAt,
    Instant updatedAt
) {

    static ProductResponse from(Product product) {
        Category category = product.getCategory();
        return new ProductResponse(
            product.getId(),
            category.getId(),
            category.getName(),
            product.getSku(),
            product.getName(),
            product.getDescription(),
            product.getUnitPrice(),
            product.isActive(),
            product.getCreatedAt(),
            product.getUpdatedAt()
        );
    }
}
