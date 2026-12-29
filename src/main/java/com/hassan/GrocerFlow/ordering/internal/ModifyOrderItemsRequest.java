package com.hassan.GrocerFlow.ordering.internal;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.List;

public record ModifyOrderItemsRequest(
    @Min(value = 0, message = "expectedVersion must be at least 0")
    Long expectedVersion,

    @NotNull(message = "items is required")
    @NotEmpty(message = "items must not be empty")
    List<@NotNull(message = "item must not be null") @Valid OrderItemPatch> items,

    @Size(max = 255, message = "Reason must not exceed 255 characters")
    String reason
) {
}
