package com.hassan.GrocerFlow.inventory;

import java.util.Objects;

public record ReservationLine(Long productId, int quantity) {

    public ReservationLine {
        Objects.requireNonNull(productId, "Product id must not be null");
        if (quantity <= 0) {
            throw new IllegalArgumentException("Reservation quantity must be > 0");
        }
    }
}
