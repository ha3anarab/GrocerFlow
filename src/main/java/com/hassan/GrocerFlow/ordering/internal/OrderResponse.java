package com.hassan.GrocerFlow.ordering.internal;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

public record OrderResponse(
    UUID id,
    String idempotencyKey,
    Long customerId,
    OrderStatus status,
    BigDecimal totalAmount,
    Instant placedAt,
    Instant createdAt,
    Instant updatedAt,
    Long version,
    List<OrderItemResponse> items,
    List<OrderStatusHistoryResponse> statusHistory
) {

    static OrderResponse from(Order order, List<OrderStatusHistory> history) {
        List<OrderItemResponse> itemResponses = order.getItems().stream()
            .map(OrderItemResponse::from)
            .toList();
        List<OrderStatusHistoryResponse> historyResponses = history.stream()
            .map(OrderStatusHistoryResponse::from)
            .toList();
        return new OrderResponse(
            order.getId(),
            order.getIdempotencyKey(),
            order.getCustomerId(),
            order.getStatus(),
            order.getTotalAmount(),
            order.getPlacedAt(),
            order.getCreatedAt(),
            order.getUpdatedAt(),
            order.getVersion(),
            itemResponses,
            historyResponses
        );
    }
}
