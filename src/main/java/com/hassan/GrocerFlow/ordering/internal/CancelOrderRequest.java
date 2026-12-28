package com.hassan.GrocerFlow.ordering.internal;

import jakarta.validation.constraints.Size;

public record CancelOrderRequest(
    @Size(max = 255, message = "Reason must not exceed 255 characters")
    String reason
) {
}
