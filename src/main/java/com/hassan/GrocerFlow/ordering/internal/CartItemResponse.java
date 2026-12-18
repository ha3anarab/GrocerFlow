package com.hassan.GrocerFlow.ordering.internal;

import java.math.BigDecimal;
import java.time.Instant;

public record CartItemResponse(
    Long id,
    Long productId,
    int quantity,
    BigDecimal unitPrice,
    BigDecimal lineTotal,
    Instant addedAt
) {

    static CartItemResponse from(CartItem item) {
        return new CartItemResponse(
            item.getId(),
            item.getProductId(),
            item.getQuantity(),
            item.getUnitPrice(),
            item.lineTotal(),
            item.getAddedAt()
        );
    }
}
