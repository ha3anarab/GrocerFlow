package com.hassan.GrocerFlow.ordering.internal;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

public record TransitionOrderRequest(
    @NotNull(message = "Target status is required")
    OrderStatus targetStatus,

    @Size(max = 255, message = "Reason must not exceed 255 characters")
    String reason
) {
}
