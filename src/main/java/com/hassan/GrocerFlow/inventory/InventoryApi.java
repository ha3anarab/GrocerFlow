package com.hassan.GrocerFlow.inventory;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface InventoryApi {

    Optional<StockSummary> findByProductId(Long productId);

    /**
     * Atomically reserves stock for every line of an order inside the caller's transaction.
     * Throws {@code ConflictException} (and leaves nothing reserved once the caller rolls back)
     * when any line has no stock row or insufficient quantity.
     */
    void reserveForOrder(UUID orderId, List<ReservationLine> lines);
}
