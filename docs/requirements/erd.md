# GrocerFlow — ERD v1 (Phase 0)

- **Status:** v1 — D2 deliverable (2026-12-02)
- **Scope:** Phase 0 entities, cardinality, constraints, index strategy
- **Related:** [product-requirements.md](product-requirements.md) (D1) · [phase0-plan.md](../plan/phase0-plan.md) · [ADR-003](../adr/003-module-boundaries-and-data-ownership.md)
- **Implements:** Flyway `V1__create_phase0_schema.sql` (D4)

---

## 1. Resolved open questions (product-requirements §8)

### Q1 — Price storage: snapshot vs live join → **snapshot**

`order_items.unit_price` (and `cart_items.unit_price`) **snapshot the price at the moment of the action** (cart item added / order placed).

- Rationale: an order is a financial commitment — it must not silently change when the catalog price changes later. Snapshot is auditable and dispute-proof.
- The catalog's live price is a **display/browsing** concern only.
- `cart_items.unit_price` is informational (refreshed on re-add); the **binding** snapshot is `order_items.unit_price`.

### Q2 — Stock per product vs per location → **one stock row per product (no location column)**

Phase 0 = single warehouse. `stock.product_id` is `UNIQUE` and **no `location_id` column is added**.

- Rationale: reserving a dead nullable column now is a smell; the column only has meaning when locations exist (Phase 2).
- Migration path (Phase 2, documented here so the decision is reversible): add `location_id`, change the unique constraint from `UNIQUE(product_id)` to `UNIQUE(product_id, location_id)`, backfill one default location.

### Q3 — Reservation table vs conditional UPDATE → **both, at different layers**

- The `reservations` table is **in the ERD now**: it is the audit trail of *who reserved what, for which order, and when it was released* (needed by W3/F5 even in the minimal Phase 0 model, and required for Phase 1 cancel-with-release).
- The **mechanism** that prevents overselling (conditional `UPDATE ... WHERE quantity_on_hand >= :q` vs optimistic locking) is a separate decision → **ADR-004, written at D9**. This ERD leaves room for both:
  - `stock.version` column exists → usable by JPA `@Version` if optimistic locking wins.
  - `stock.quantity_on_hand` CHECK + row layout → ideal for a conditional update if that wins.
- Reservation row, stock decrement, and order insert commit **in one transaction** (W2, F3).

## 2. Module ownership (→ ADR-003)

| Module | Owns tables |
|--------|------------|
| **identity** | `users` (created at D13 — V2 migration) |
| **catalog** | `categories`, `products` |
| **inventory** | `stock`, `stock_movements`, `reservations` |
| **ordering** | `carts`, `cart_items`, `orders`, `order_items`, `order_status_history` |

**Cross-module reference rule (enforced by ADR-003):** foreign-key constraints exist **only inside one module**. A column that points into another module's table (`stock.product_id`, `cart_items.product_id`, `order_items.product_id`, `carts.customer_id`) is a **plain column without a DDL foreign key**. The owning module validates through the referenced module's API — e.g. `ordering` calls `catalog`'s product API to confirm the product exists and is active before reserving. Cross-module consistency in Phase 0 = one local transaction; from Phase 4 this becomes event-driven (outbox).

Consequence: **referential integrity across modules is application-enforced** and must be covered by integration tests (D14), not by the DB.

## 3. Entity definitions

> `timestamptz` throughout. `id bigint` = `BIGINT GENERATED ALWAYS AS IDENTITY`. `uuid` = `UUID DEFAULT gen_random_uuid()` (built-in, PG 13+).

### identity (D13)

**`users`**

| Column | Type | Constraints | Notes |
|---|---|---|---|
| id | bigint | PK | |
| email | varchar(255) | NOT NULL, UNIQUE | login |
| username | varchar(50) | NOT NULL, UNIQUE | |
| password_hash | varchar(255) | NOT NULL | |
| full_name | varchar(100) | NOT NULL | |
| role | varchar(20) | NOT NULL, DEFAULT `'CUSTOMER'`, CHECK (`role` IN (`'CUSTOMER'`, `'ADMIN'`)) | D13 / ADR-006 |
| created_at | timestamptz | NOT NULL, DEFAULT `now()` | |

### catalog

**`categories`**

| Column | Type | Constraints |
|---|---|---|
| id | bigint | PK |
| name | varchar(100) | NOT NULL, UNIQUE (`LOWER(name)` via `V3`, case-insensitive) |
| description | varchar(255) | NULL |
| created_at | timestamptz | NOT NULL, DEFAULT `now()` |
| updated_at | timestamptz | NOT NULL, DEFAULT `now()` |

**`products`**

| Column | Type | Constraints | Notes |
|---|---|---|---|
| id | bigint | PK | |
| category_id | bigint | NOT NULL, **FK → categories(id)** (intra-module) | |
| sku | varchar(50) | NOT NULL, UNIQUE | stable immutable public identifier (set at creation, not updatable) |
| name | varchar(200) | NOT NULL | |
| description | varchar(500) | NULL | |
| unit_price | numeric(10,2) | NOT NULL, CHECK (`unit_price` ≥ 0) | live/display price |
| is_active | boolean | NOT NULL, DEFAULT `true` | F4: cart/order validation checks this via API |
| created_at / updated_at | timestamptz | NOT NULL, DEFAULT `now()` | |

### inventory

**`stock`** — `0..1` row per product until initialized via the Inventory API (Q2); checkout rejects missing stock with `409 Conflict`

| Column | Type | Constraints | Notes |
|---|---|---|---|
| id | bigint | PK | |
| product_id | bigint | NOT NULL, **UNIQUE** (plain cross-module reference — no FK) | the D10 race happens on this row |
| quantity_on_hand | integer | NOT NULL, DEFAULT 0, CHECK (`quantity_on_hand` ≥ 0) | invariant: never negative |
| version | bigint | NOT NULL, DEFAULT 0 | room for ADR-004 (`@Version` if optimistic locking wins) |
| updated_at | timestamptz | NOT NULL, DEFAULT `now()` | |

**`stock_movements`** — append-only ledger (W3)

| Column | Type | Constraints | Notes |
|---|---|---|---|
| id | bigint | PK | |
| stock_id | bigint | NOT NULL, **FK → stock(id)** (intra-module) | |
| product_id | bigint | NOT NULL (plain cross-module reference) | denormalized for history queries |
| type | varchar(20) | NOT NULL, CHECK (`type` IN (`'IN'`,`'OUT'`,`'ADJUSTMENT'`,`'RELEASE'`)) | |
| quantity_delta | integer | NOT NULL, CHECK (`type` IN (`'IN'`,`'RELEASE'`) ⇒ `> 0`, `'OUT'` ⇒ `< 0`, `'ADJUSTMENT'` ⇒ `<> 0`) | signed: IN/RELEASE `+q`, OUT `−q`, ADJUSTMENT `±q` |
| reference | varchar(100) | NULL | `'ORDER:<uuid>'` / `'MANUAL:<note>'` / `'INIT:<sku>'` |
| occurred_at | timestamptz | NOT NULL, DEFAULT `now()` | |
| created_at | timestamptz | NOT NULL, DEFAULT `now()` | |

**`reservations`**

| Column | Type | Constraints | Notes |
|---|---|---|---|
| id | bigint | PK | |
| order_id | uuid | NOT NULL (plain cross-module reference → ordering) | set at creation — Phase 0 creates reservations inside the order transaction |
| product_id | bigint | NOT NULL (plain cross-module reference → catalog) | |
| quantity | integer | NOT NULL, CHECK (`quantity` > 0) | |
| status | varchar(20) | NOT NULL, DEFAULT `'ACTIVE'`, CHECK (`status` IN (`'ACTIVE'`,`'RELEASED'`)) | Phase 0: `ACTIVE` only; `RELEASED` used from Phase 1 cancel |
| created_at | timestamptz | NOT NULL, DEFAULT `now()` | |
| released_at | timestamptz | NULL | |
| — | — | **UNIQUE (`order_id`, `product_id`)** | one reservation per line |
| — | — | CHECK ((`status` = `'ACTIVE'` AND `released_at` IS NULL) OR (`status` = `'RELEASED'` AND `released_at` IS NOT NULL)) | state/timestamp consistency |

### ordering

**`carts`**

| Column | Type | Constraints | Notes |
|---|---|---|---|
| id | uuid | PK | |
| customer_id | bigint | NULL (plain cross-module reference → identity) | NULL = anonymous cart until D13 |
| created_at / updated_at | timestamptz | NOT NULL, DEFAULT `now()` | |

**`cart_items`**

| Column | Type | Constraints | Notes |
|---|---|---|---|
| id | bigint | PK | |
| cart_id | uuid | NOT NULL, **FK → carts(id) ON DELETE CASCADE** (intra-module) | |
| product_id | bigint | NOT NULL (plain cross-module reference → catalog) | |
| quantity | integer | NOT NULL, CHECK (`quantity` > 0) | re-adding the same product increments quantity (via UNIQUE below) |
| unit_price | numeric(10,2) | NOT NULL, CHECK (`unit_price` ≥ 0) | snapshot at add time (W1) — informational |
| added_at | timestamptz | NOT NULL, DEFAULT `now()` | |
| — | — | **UNIQUE (`cart_id`, `product_id`)** | one line per product per cart |

> Stock is **not** checked at cart time — the cart is a soft intent. Availability is enforced at place-order (W2/F1).

**`orders`**

| Column | Type | Constraints | Notes |
|---|---|---|---|
| id | uuid | PK | public identifier — no enumerable sequence |
| idempotency_key | varchar(36) | NOT NULL, **UNIQUE** | client-generated UUID per submit attempt; **F2**: duplicate submit returns the existing order, no double reservation |
| customer_id | bigint | NULL (plain cross-module reference → identity) | |
| status | varchar(20) | NOT NULL, DEFAULT `'PENDING'`, CHECK (`status` IN (`'PENDING'`,`'CONFIRMED'`,`'CANCELLED'`)) | Phase 0 states only (W4) |
| total_amount | numeric(12,2) | NOT NULL, CHECK (`total_amount` ≥ 0) | invariant: = Σ `order_items.quantity × unit_price` (app-enforced, tested) |
| placed_at | timestamptz | NULL | set when → `CONFIRMED` |
| created_at | timestamptz | NOT NULL, DEFAULT `now()` | |

**`order_items`**

| Column | Type | Constraints | Notes |
|---|---|---|---|
| id | bigint | PK | |
| order_id | uuid | NOT NULL, **FK → orders(id)** (intra-module) | |
| product_id | bigint | NOT NULL (plain cross-module reference → catalog) | |
| quantity | integer | NOT NULL, CHECK (`quantity` > 0) | |
| unit_price | numeric(10,2) | NOT NULL, CHECK (`unit_price` ≥ 0) | **binding snapshot** (Q1) |
| — | — | **UNIQUE (`order_id`, `product_id`)** | one line per product per order (matches `reservations`) |

**`order_status_history`**

| Column | Type | Constraints | Notes |
|---|---|---|---|
| id | bigint | PK | |
| order_id | uuid | NOT NULL, **FK → orders(id)** (intra-module) | |
| status | varchar(20) | NOT NULL, CHECK (`status` IN (`'PENDING'`,`'CONFIRMED'`,`'CANCELLED'`)) | |
| reason | varchar(255) | NULL | e.g. `REJECTED:insufficient_stock:product_id=17` |
| occurred_at | timestamptz | NOT NULL, DEFAULT `now()` | |

> First row (`PENDING`) is written in the same transaction as the order insert.

## 4. ER diagram

```mermaid
erDiagram
    CATEGORIES {
        bigint id PK
        varchar name UK
        varchar description
    }
    PRODUCTS {
        bigint id PK
        bigint category_id FK
        varchar sku UK
        varchar name
        numeric unit_price
        boolean is_active
    }
    STOCK {
        bigint id PK
        bigint product_id UK
        integer quantity_on_hand
        bigint version
    }
    STOCK_MOVEMENTS {
        bigint id PK
        bigint stock_id FK
        bigint product_id
        varchar type
        integer quantity_delta
        varchar reference
    }
    RESERVATIONS {
        bigint id PK
        uuid order_id
        bigint product_id
        integer quantity
        varchar status
    }
    CARTS {
        uuid id PK
        bigint customer_id
    }
    CART_ITEMS {
        bigint id PK
        uuid cart_id FK
        bigint product_id
        integer quantity
        numeric unit_price
    }
    ORDERS {
        uuid id PK
        varchar idempotency_key UK
        bigint customer_id
        varchar status
        numeric total_amount
    }
    ORDER_ITEMS {
        bigint id PK
        uuid order_id FK
        bigint product_id
        integer quantity
        numeric unit_price
    }
    ORDER_STATUS_HISTORY {
        bigint id PK
        uuid order_id FK
        varchar status
        varchar reason
    }

    CATEGORIES ||--o{ PRODUCTS : "contains"
    PRODUCTS ||--o| STOCK : "has stock (0..1 until initialized)"
    STOCK ||--o{ STOCK_MOVEMENTS : "ledger"
    PRODUCTS ||--o{ RESERVATIONS : "reserved by"
    ORDERS ||--o{ RESERVATIONS : "holds"
    CARTS ||--o{ CART_ITEMS : "contains"
    ORDERS ||--o{ ORDER_ITEMS : "contains"
    ORDERS ||--o{ ORDER_STATUS_HISTORY : "trail"
```

**Cardinality summary:** category 1—\* product · product 1—0..1 stock (Phase 0, initialized via Inventory API) · stock 1—\* movements · order 1—\* items/history/reservations · cart 1—\* items · customer 1—\* carts/orders (from D13).

## 5. Invariants

| # | Invariant | Enforced by |
|---|-----------|-------------|
| I1 | `quantity_on_hand` ≥ 0, never oversold | DB CHECK + reservation mechanism (ADR-004, D9) + race test (D10) |
| I2 | `quantity_on_hand` = Σ `quantity_delta` of its movements | application, **tested** (D10/D14) |
| I3 | `orders.total_amount` = Σ `order_items.quantity × unit_price` | application, **tested** |
| I4 | state machine: `PENDING → CONFIRMED`, `PENDING → CANCELLED` only in Phase 0 | application (transition method), **tested** |
| I5 | one order per `idempotency_key`; duplicate submit = same order, no second reservation | DB UNIQUE (F2) |
| I6 | all order items reference active, sellable products at place time | application via catalog API (F4) |

```mermaid
stateDiagram-v2
    [*] --> PENDING : order created (tx)
    PENDING --> CONFIRMED : all lines reserved (same tx)
    PENDING --> CANCELLED : Phase 1/4 async reject (Phase 0 sync failure rolls back w/ 409)
    CONFIRMED --> CANCELLED : Phase 1 — releases reservations
```

## 6. Index strategy

| Index | Table | Type | Serves |
|---|---|---|---|
| `UNIQUE(product_id)` | stock | unique | the reservation hot path: `UPDATE stock ... WHERE product_id=? AND quantity_on_hand>=?` row-locks exactly this row (D9/D10) |
| `UNIQUE(idempotency_key)` | orders | unique | F2 duplicate-submit lookup |
| `UNIQUE(sku)` | products | unique | product lookup by SKU (catalog API) |
| `UNIQUE(LOWER(name))` | categories | unique (functional) | case-insensitive category uniqueness (`V3`) |
| `UNIQUE(cart_id, product_id)` | cart_items | unique | re-add = increment; cart read |
| `UNIQUE(order_id, product_id)` | reservations | unique | one reservation per line; per-order release (Phase 1) |
| `UNIQUE(order_id, product_id)` | order_items | unique | one line per product per order; also serves order detail lookup |
| `(product_id, occurred_at DESC)` | stock_movements | btree | movement-history listing per product |
| `(order_id)` | order_status_history | btree | order status history page |
| `(customer_id)` | orders | btree | "my orders" (D13) |
| `(status, created_at DESC)` | orders | btree | ops/admin order view |
| partial `(product_id) WHERE status='ACTIVE'` | reservations | btree (partial) | active reservations per product (Phase 1 cancel/reporting) |

Deliberately **not** indexed in Phase 0: `products.category_id` gets a plain btree (browsing is the top query); partial index `WHERE is_active` and any JSONB usage are deferred until queries prove the need.

## 7. Flyway mapping (D4)

- `V1__create_phase0_schema.sql` — DDL-only for all tables in §3 except `users`, created in FK-dependency order: `categories` → `products` → `stock` → `stock_movements` → `reservations` → `carts` → `cart_items` → `orders` → `order_items` → `order_status_history`.
- `db/seed/R__dev_seed.sql` — idempotent dev-only repeatable seed (a few categories + products with initial `IN` movements), loaded only when the `dev` Spring profile is active (`application-dev.properties`). Keeping seed data out of `V1` keeps integration tests isolated.
- `V2__create_identity.sql` — `users` (D13).
- `V3__enforce_category_name_case_insensitive_unique.sql` — functional unique index `uq_categories_name_lower` on `categories (LOWER(name))`.
- No `ddl-auto=update` anywhere (`spring.jpa.hibernate.ddl-auto=validate`); schema changes are migrations only (milestone rule).

## 8. Deferred / open

- **ADR-004** — resolved 2026-12-20 ([004-inventory-reservation-strategy.md](../adr/004-inventory-reservation-strategy.md)): atomic conditional `UPDATE` (`version = version + 1`, `productId ASC` ordering) and full rollback + `409 Conflict` preserving the cart on reservation failure (`PENDING → CANCELLED` retained for Phase 1/4).
- **ADR-006** — resolved 2026-12-20 ([006-authentication-and-authorization.md](../adr/006-authentication-and-authorization.md)): `users` table (`V2__create_identity.sql`) with `CUSTOMER` and `ADMIN` roles; stateless HS256 JWT; ownership checks on carts/orders/idempotency keys.
- Multi-location stock, partial fulfillment, delivery slots — Phase 2/3 per requirements §7 backlog.
