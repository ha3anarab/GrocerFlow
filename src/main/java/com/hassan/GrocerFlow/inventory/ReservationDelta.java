package com.hassan.GrocerFlow.inventory;

import java.util.Objects;

public record ReservationDelta(Long productId, int delta) {

    public ReservationDelta {
        Objects.requireNonNull(productId, "Product id must not be null");
        if (delta == Integer.MIN_VALUE) {
            throw new IllegalArgumentException("Reservation delta is out of range");
        }
    }
}
