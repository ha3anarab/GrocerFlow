package com.hassan.GrocerFlow.ordering.internal;

import java.time.Instant;

public record OrderStatusHistoryResponse(
    Long id,
    OrderStatus status,
    String reason,
    Instant occurredAt,
    Long actorId,
    OrderActorRole actorRole
) {

    static OrderStatusHistoryResponse from(OrderStatusHistory entry) {
        return new OrderStatusHistoryResponse(
            entry.getId(),
            entry.getStatus(),
            entry.getReason(),
            entry.getOccurredAt(),
            entry.getActorId(),
            entry.getActorRole()
        );
    }
}
