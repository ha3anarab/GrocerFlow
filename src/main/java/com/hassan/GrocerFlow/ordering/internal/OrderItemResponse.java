package com.hassan.GrocerFlow.ordering.internal;

import java.math.BigDecimal;

public record OrderItemResponse(
    Long id,
    Long productId,
    int quantity,
    BigDecimal unitPrice,
    BigDecimal lineTotal
) {

    static OrderItemResponse from(OrderItem item) {
        return new OrderItemResponse(
            item.getId(),
            item.getProductId(),
            item.getQuantity(),
            item.getUnitPrice(),
            item.lineTotal()
        );
    }
}
