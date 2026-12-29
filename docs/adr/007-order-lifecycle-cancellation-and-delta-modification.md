# ADR-007 — Order Lifecycle, Cancellation & Delta Modification

- **Status:** accepted
- **Date:** 2026-12-29 (proposed 2026-12-25)

## Context

Phase 0 supports only a minimal checkout slice (`PENDING → CONFIRMED`). Real grocery fulfillment platforms (such as Picnic) require customers to cancel or adjust their order after confirmation and before warehouse picking starts (the **cutoff**).

Naive implementations introduce four classic failure modes:
1. **Double release:** concurrent cancel requests inflate `stock.quantity_on_hand` twice.
2. **Cancel/edit races & lost updates:** an edit commits right after a cancel or overwrites a concurrent edit from another browser tab.
3. **Deadlocks:** modifying multiple items acquires stock row locks in arbitrary order.
4. **Ledger drift:** direct stock updates bypass `stock_movements`, breaking **Invariant I2** (`quantity_on_hand = SUM(quantity_delta)`).

## Decision

1. **Full `OrderStatus` state machine with cutoff before `PICKING`:**
   - States: `PENDING → CONFIRMED → PICKING → PACKED → OUT_FOR_DELIVERY → DELIVERED`, plus `PENDING | CONFIRMED → CANCELLED`.
   - Customer cancellation and item edits are permitted **only** while `status = 'CONFIRMED'` (admins may also cancel `PENDING` if encountered internally). Once `PICKING` starts via `ADMIN` transition (`POST /api/v1/orders/{orderId}/transition`), cancel and edit are rejected with `409 Conflict`.
2. **Dual concurrency guard on `orders`:**
   - `orders` adds `version BIGINT NOT NULL DEFAULT 0` and `updated_at TIMESTAMPTZ`.
   - Both cancel and modify acquire `PESSIMISTIC_WRITE` on the `orders` row to serialize concurrent lifecycle operations on the same order.
   - Modify additionally validates client-supplied `expectedVersion` (or `If-Match` header) against `orders.version`, returning `409 Conflict` on mismatch to prevent lost updates across stale UI tabs.
3. **Single-transaction synchronous release & delta adjustment (`ADR-003` / `ADR-004`):**
   - `ordering` delegates to `InventoryApi.releaseForOrder(orderId, reference)` and `InventoryApi.adjustReservationsForOrder(orderId, deltas, reference)` inside the same PostgreSQL transaction.
   - All stock and reservation mutations run in **ascending `productId` order** to prevent circular-wait deadlocks.
   - Cancellation uses a conditional update on `reservations` (`WHERE id = :id AND status = 'ACTIVE'`), failing fast if rows updated != 1 so double release is impossible.
   - Every quantity change appends a matching row to `stock_movements` (`RELEASE` with `CANCEL:<orderId>` / `ORDER_MOD:<orderId>`, or `OUT` with `ORDER_MOD:<orderId>`), preserving **Invariant I2**.
4. **Delta-based modification & Picnic pricing rule:**
   - Compute `delta = newQty - oldQty` per product; reject an empty resulting order with `400 Bad Request`.
   - Only the delta hits `stock` (no unnecessary release-all + re-reserve-all churn, which would increase contention and spurious failures on hot SKUs).
   - **Pricing rule (Picnic model):** new items or quantity increases (`delta > 0`) validate active status via `CatalogApi` and snapshot the **live** catalog `unit_price`; unchanged or decreased lines (`delta <= 0`) keep the **existing snapshotted** `order_items.unit_price`.
   - Recompute `orders.total_amount` enforcing `Order.MAX_TOTAL_AMOUNT`; any stock shortage rolls back the **entire** transaction with `409 Conflict`.
   - Existing `(order_id, product_id)` reservation rows are updated/reactivated in place (`UNIQUE(order_id, product_id)`), while `stock_movements` remains strictly append-only.
5. **Auditability:**
   - `order_status_history` adds `actor_id` (plain cross-module ref, no FK) and `actor_role` (`CUSTOMER`, `ADMIN`, `SYSTEM`).

## Alternatives considered

- **Cancel-and-recreate order on edit:** simpler code, but breaks order identity, generates unnecessary release/reserve churn on hot SKUs, and loses original order history.
- **Asynchronous event-based stock release:** requires Outbox + idempotent consumers, deliberately deferred until Phase 4 (`ADR-005`) when services/brokers are introduced.
- **Refreshing every line's price to live catalog price on any edit:** penalizes customers whose unrelated items increased in price when they only removed an item; rejected in favor of the Picnic asymmetric rule.

## Consequences

- Zero double-release, zero overselling during edits, and strict preservation of Invariant I2 across cancel and edit flows.
- Slight schema addition in Flyway `V4__phase1_order_lifecycle.sql` (`orders.version`, `orders.updated_at`, expanded status checks, history actor columns).
- Order edits remain atomic and consistent locally until Phase 4 introduces asynchronous outbox events.
- **Verification status:** full lifecycle schema & constraints (`FlywaySchemaMigrationTests`), state machine & cutoff unit rules (`OrderStateMachineTests`), atomic release & delta adjustments incl. EPQ conflict and lock-order proofs (`InventoryReleaseAndDeltaTests`), cancel/transition/modify REST & security contracts incl. Picnic pricing, `If-Match`/`ETag`, F16, and trigger rollbacks (`OrderLifecycleApiTests`, `SecurityAndValidationApiTests`), and end-to-end concurrency proofs (`OrderLifecycleConcurrencyTests`: 10-thread F11 double-cancel, deterministic both-ordering F12 cancel vs modify via `pg_blocking_pids`, live cancel-vs-modify race, 6-thread same-version double-modify lost-update guard, F13 modify-vs-`PICKING` cutoff race, F14 edit-increase vs checkouts scarce-SKU races, and 10-thread mixed checkout/edit/cancel deadlock freedom) all pass (**117/117** backend tests, `P1-D7` complete `2026-12-29`).
