package com.hassan.GrocerFlow.inventory.internal;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;

public record InitializeStockRequest(
    @NotNull @Positive Long productId,
    @Min(0) int initialQuantity
) {
}
