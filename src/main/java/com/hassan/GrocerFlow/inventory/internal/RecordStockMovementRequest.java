package com.hassan.GrocerFlow.inventory.internal;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

public record RecordStockMovementRequest(
    @NotNull MovementType type,
    @NotNull Integer quantityDelta,
    @Size(max = 100) String reference
) {
}
