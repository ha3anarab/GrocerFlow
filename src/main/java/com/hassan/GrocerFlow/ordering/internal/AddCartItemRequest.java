package com.hassan.GrocerFlow.ordering.internal;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;

public record AddCartItemRequest(
    @NotNull(message = "productId is required")
    @Positive(message = "productId must be positive")
    Long productId,

    @NotNull(message = "quantity is required")
    @Min(value = 1, message = "quantity must be at least 1")
    @Max(value = 99, message = "quantity must be at most 99")
    Integer quantity
) {
}
