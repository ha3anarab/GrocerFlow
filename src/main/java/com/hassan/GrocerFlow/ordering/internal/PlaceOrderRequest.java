package com.hassan.GrocerFlow.ordering.internal;

import jakarta.validation.constraints.NotNull;
import java.util.UUID;

public record PlaceOrderRequest(
    @NotNull(message = "cartId is required")
    UUID cartId,

    @NotNull(message = "idempotencyKey is required")
    UUID idempotencyKey,

    Long customerId
) {
}
