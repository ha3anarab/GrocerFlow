package com.hassan.GrocerFlow.inventory;

import java.time.Instant;

public record StockSummary(
    Long id,
    Long productId,
    int quantityOnHand,
    Long version,
    Instant updatedAt
) {
}
