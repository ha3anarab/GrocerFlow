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

    /**
     * Atomically releases all active reservations for an order inside the caller's transaction,
     * restoring stock quantities and appending {@code RELEASE} ledger movements in ascending
     * {@code productId} order. Safe no-op when no active reservations exist; throws
     * {@code ConflictException} on concurrent double-release.
     */
    void releaseForOrder(UUID orderId, String reference);

    /**
     * Atomically adjusts reservations for an order inside the caller's transaction using signed
     * deltas in ascending {@code productId} order. Positive deltas decrement stock and upsert or
     * reactivate active reservations (appending {@code OUT} movements); negative deltas decrement
     * or release active reservations and restore stock (appending {@code RELEASE} movements);
     * zero deltas are no-ops. Throws {@code ConflictException} (triggering full rollback) when
     * stock is insufficient or an active reservation cannot satisfy a negative delta.
     */
    void adjustReservationsForOrder(UUID orderId, List<ReservationDelta> deltas, String reference);
}
