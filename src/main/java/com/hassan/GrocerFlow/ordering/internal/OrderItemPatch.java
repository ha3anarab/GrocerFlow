package com.hassan.GrocerFlow.ordering.internal;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;

public record OrderItemPatch(
    @NotNull(message = "productId is required")
    @Positive(message = "productId must be positive")
    Long productId,

    @NotNull(message = "quantity is required")
    @Min(value = 0, message = "quantity must be at least 0")
    @Max(value = Order.MAX_ITEM_QUANTITY, message = "quantity must be at most 99")
    Integer quantity
) {
}
