package com.hassan.GrocerFlow.ordering.internal;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

public record CartResponse(
    UUID id,
    Long customerId,
    List<CartItemResponse> items,
    BigDecimal subtotal,
    Instant createdAt,
    Instant updatedAt
) {

    static CartResponse from(Cart cart) {
        List<CartItemResponse> itemResponses = cart.getItems().stream()
            .map(CartItemResponse::from)
            .toList();
        return new CartResponse(
            cart.getId(),
            cart.getCustomerId(),
            itemResponses,
            cart.calculateSubtotal(),
            cart.getCreatedAt(),
            cart.getUpdatedAt()
        );
    }
}
