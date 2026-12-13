package com.hassan.GrocerFlow.catalog;

import java.math.BigDecimal;

public record ProductSummary(
    Long id,
    Long categoryId,
    String sku,
    String name,
    BigDecimal unitPrice,
    boolean active
) {
}
