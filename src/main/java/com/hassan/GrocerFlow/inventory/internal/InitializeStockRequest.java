package com.hassan.GrocerFlow.inventory.internal;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;

public record InitializeStockRequest(
    @NotNull Long productId,
    @Min(0) int initialQuantity
) {
}
