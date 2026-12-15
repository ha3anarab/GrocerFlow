package com.hassan.GrocerFlow.inventory.internal;

import java.time.Instant;

public record StockMovementResponse(
    Long id,
    Long stockId,
    Long productId,
    MovementType type,
    int quantityDelta,
    String reference,
    Instant occurredAt,
    Instant createdAt
) {

    static StockMovementResponse from(StockMovement movement) {
        return new StockMovementResponse(
            movement.getId(),
            movement.getStock().getId(),
            movement.getProductId(),
            movement.getType(),
            movement.getQuantityDelta(),
            movement.getReference(),
            movement.getOccurredAt(),
            movement.getCreatedAt()
        );
    }
}
