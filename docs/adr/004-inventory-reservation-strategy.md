# ADR-004 — Inventory reservation strategy

- **Status:** accepted
- **Date:** 2026-12-20

## Context

In GrocerFlow's Phase 0 vertical slice (`cart → order → atomic stock reservation → confirmed order`), placing an order must prevent overselling under concurrent checkouts while keeping all invariants intact:

1. **No overselling (Invariant I1):** `stock.quantity_on_hand` must never drop below zero, even when multiple orders race for the last unit.
2. **Audit & ledger consistency (Invariant I2):** every successful stock decrement must atomically write both a `reservations` row (`ACTIVE`) and a `stock_movements` row (`OUT`, negative delta, `reference = ORDER:<uuid>`).
3. **Deadlock freedom:** concurrent multi-item orders referencing overlapping products in opposite order must not deadlock.
4. **Coexistence with `@Version` manual movements:** manual stock adjustments (`InventoryService.recordMovement`) use JPA optimistic locking on `stock.version`.
5. **Failure-handling contradiction:** `docs/requirements/product-requirements.md` (W2/F1/F3) specifies full transaction rollback + `409 Conflict` with the cart preserved on reservation failure, whereas the `docs/requirements/erd.md` state diagram previously implied persisting `PENDING → CANCELLED` on race loss (requiring a second `REQUIRES_NEW` transaction).

## Decision

1. **Atomic conditional `UPDATE` on `stock`:**
   ```sql
   UPDATE stock
      SET quantity_on_hand = quantity_on_hand - :quantity,
          version = version + 1,
          updated_at = now()
    WHERE product_id = :productId
      AND quantity_on_hand >= :quantity
   ```
   - `0` affected rows immediately signals insufficient stock without reading stale state first.
   - Incrementing `version = version + 1` ensures interoperability with JPA `@Version` used by manual stock movements (`recordMovement`), preventing lost updates.
   - In Spring Data JPA (`@Modifying(flushAutomatically = true, clearAutomatically = false)`), `clearAutomatically` is deliberately kept `false` so managed `Order` and `Cart` entities in the caller's transaction remain attached; scalar projections and `getReferenceById` avoid caching stale `Stock` entities in Hibernate's L1 cache.
2. **Deterministic lock ordering (`productId ASC`):** `InventoryService.reserveForOrder` sorts reservation lines by `productId ASC` before executing updates (even if the caller already sorted), eliminating circular row-lock waits across multi-item orders.
3. **Single local ACID transaction & flush order:**
   1. Lock cart row (`PESSIMISTIC_WRITE`) and validate active products via `CatalogApi`.
   2. Create `Order` (`PENDING`) and `saveAndFlush` **first** to allocate the UUID and acquire the `orders.idempotency_key` unique index lock before touching `stock`.
   3. Call `InventoryApi.reserveForOrder(orderId, lines)` (returns `void`; the caller only needs success or a `ConflictException`) to execute conditional updates and insert `stock_movements` (`OUT`) + `reservations` (`ACTIVE`).
   4. Transition `Order` to `CONFIRMED` (`placedAt` set, `STOCK_RESERVED` history appended), `saveAndFlush`, and clear the cart.
4. **Full rollback + `409 Conflict` on reservation failure:** if any line fails (missing stock row or insufficient quantity), `ConflictException` rolls back the entire transaction — `orders`, `order_items`, `order_status_history`, and any earlier line's stock decrement, movement, and reservation — leaving the cart intact and the `idempotency_key` unlocked for retry after cart adjustment or restock. `Order.cancel(reason)` remains on the domain entity for future phases (Phase 1 payment timeouts / Phase 4 async Saga rejections).
5. **No stock-level leakage:** the `409` `ProblemDetail` only names the product (`Insufficient stock for product <id>`) and uses the same message for "not initialized" and "not enough"; the requested vs. available quantities are written to the application log only, because exact stock levels are business-sensitive.
6. **No public reservation read API in Phase 0:** reservations are an internal warehouse concern owned by `inventory`; tests assert on the `reservations` table directly. If ops tooling needs it later, it is exposed as an inventory-owned collection (`GET /api/v1/inventory/reservations?orderId=…`), never nested under an `ordering` resource path.

## Alternatives considered

- **Optimistic locking (`@Version` + retry loop):** avoids holding row locks during reads, but under hot-SKU contention (e.g., 20 concurrent orders when 100 units are in stock) it causes unnecessary version conflicts and retry storms even when stock is sufficient.
- **Pessimistic locking (`SELECT ... FOR UPDATE` then `UPDATE`):** safe and straightforward, but requires two database round-trips per line and holds the row lock longer than a single conditional `UPDATE`.
- **Two-transaction / `REQUIRES_NEW` `PENDING → CANCELLED` persistence:** keeps rejected attempts inside `orders`, but risks HikariCP connection-pool starvation while outer transactions hold `carts` locks, risks zombie `PENDING` orders on crash between transactions, pollutes `orders` with high-contention race losses, and complicates REST semantics and `idempotency_key` retries.

## Consequences

- Single DB round-trip per line on the hot path and zero false conflicts when sufficient stock exists.
- Clean coexistence with `@Version`-protected manual movements via `version = version + 1`.
- Complete atomicity across `ordering` and `inventory` inside Phase 0's local transaction (consistent with ADR-003); when moving to distributed messaging in Phase 4, this boundary transitions to events + Outbox (ADR-005).
- Rejected checkouts due to insufficient stock leave no `CANCELLED` row in `orders`; operational visibility into stock-out rejections will come from structured logs and metrics rather than the `orders` table.
- **Verification status:** atomicity/rollback, idempotency, `version` interop with `@Version` (deterministic stale-entity test, mutation-checked), high-contention overselling protection (`StockConcurrencyTests`: 2-way and 10-way last-unit races, 12-way scarce-stock race — mutation-checked against a naive read-then-write update where all 10 orders succeeded), hot-SKU throughput (16 concurrent orders on sufficient stock with zero false conflicts), concurrent checkouts mixed with manual restocks (no lost updates, ledger invariant intact), and deterministic `productId ASC` lock ordering (`pg_blocking_pids` + `FOR UPDATE NOWAIT`, mutation-checked by removing `.sorted(...)` which failed with PostgreSQL `55P03`) are all covered and passing (**46/46** tests, D10 complete `2026-12-20`).
