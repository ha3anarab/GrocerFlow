package com.hassan.GrocerFlow.inventory.internal;

import java.time.Instant;

public record StockResponse(
    Long id,
    Long productId,
    int quantityOnHand,
    Long version,
    Instant updatedAt
) {

    static StockResponse from(Stock stock) {
        return new StockResponse(
            stock.getId(),
            stock.getProductId(),
            stock.getQuantityOnHand(),
            stock.getVersion(),
            stock.getUpdatedAt()
        );
    }
}
