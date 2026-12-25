# GrocerFlow — Phase 1 Requirements & Architecture (Core Commerce)

- **Status:** v1 — P1-D1 deliverable (`2026-12-25`)
- **Scope:** Full order lifecycle, cutoff-enforced cancellation & delta modification, auth refresh hardening, REST pagination/filtering, OpenAPI 3, correlation IDs, Customer Store completion, and Admin Lite (`/admin`)
- **Related:** [product-requirements.md](product-requirements.md) (Phase 0 D1) · [erd.md](erd.md) (Phase 0 D2) · [decision-record.md](decision-record.md) · [phase1-plan.md](../plan/phase1-plan.md) · [ADR-007](../adr/007-order-lifecycle-cancellation-and-delta-modification.md) · [ADR-008](../adr/008-refresh-token-rotation-and-cookie-hardening.md)
- **Target alignment:** Picnic (NL) Logistics / Warehouse / Store Java engineering roles & Senior Java Backend EU market standards

---

## 1. Purpose & Phase 1 Goals

Phase 0 proved the atomic checkout vertical slice (`catalog → cart → order → atomic stock reservation → confirmed order`) with stateless JWT auth and concurrency tests. Phase 1 turns that vertical slice into a **production-shaped Core Commerce system** covering the real fulfillment edge cases that grocery e-commerce platforms face every day:

1. **Order lifecycle integrity:** complete state machine with explicit cutoff enforcement before picking begins.
2. **Safe cancellation & delta modification:** customers can cancel or edit a `CONFIRMED` order without overselling, double-releasing stock, deadlocking, or breaking the append-only `stock_movements` ledger (**Invariant I2**).
3. **Production-grade auth hardening:** replace `localStorage` JWT storage with short-lived access tokens + rotating `HttpOnly` refresh cookies with reuse detection (`ADR-008`).
4. **Mature REST & DX contracts:** standardized `PageResponse<T>` pagination/filtering, `springdoc-openapi` Swagger UI, and `X-Correlation-Id` MDC propagation.
5. **Complete end-to-end UX:** Customer Store search/filter/pagination, product detail page, cancel/edit order UI, silent refresh, and a lightweight `/admin` console to manage catalog, stock, and cutoff state transitions.

---

## 2. Scope Freeze (In vs Out)

### In scope (Phase 1)
- **Order lifecycle & state machine (`ordering`):**
  - Expanded `OrderStatus`: `PENDING`, `CONFIRMED`, `PICKING`, `PACKED`, `OUT_FOR_DELIVERY`, `DELIVERED`, `CANCELLED`.
  - Cutoff rule: customer cancel and item modification are allowed **only** in `CONFIRMED` (and `PENDING` for internal/admin cancel path). Once `PICKING` begins, both return `409 Conflict`.
  - `POST /api/v1/orders/{orderId}/cancel` — atomic reservation release + `RELEASE` movement.
  - `PATCH /api/v1/orders/{orderId}/items` — delta-based item edit with optimistic concurrency (`expectedVersion` / `If-Match`) and **Picnic pricing rule**.
  - `POST /api/v1/orders/{orderId}/transition` (`ADMIN` only) — forward lifecycle transitions (`CONFIRMED → PICKING → PACKED → OUT_FOR_DELIVERY → DELIVERED`) to enforce/demonstrate cutoff.
  - Audit trail in `order_status_history` extended with `actor_id` and `actor_role`.
- **Inventory reservation lifecycle (`inventory`):**
  - `InventoryApi.releaseForOrder(orderId, reference)` — idempotent, `productId ASC` lock ordering, conditional `UPDATE` on `reservations`, `RELEASE` movement.
  - `InventoryApi.adjustReservationsForOrder(orderId, deltas, reference)` — single-TX delta reservation/release (`OUT` for positive delta, `RELEASE` for negative delta), reactivating or updating existing `(order_id, product_id)` rows while keeping `stock_movements` strictly append-only.
- **Auth hardening (`identity`):**
  - `refresh_tokens` table (Flyway `V5`), SHA-256 token hashing, `family_id` rotation & reuse detection.
  - Short-lived HS256 access token (15 minutes, kept in frontend memory only).
  - 7-day opaque refresh token in `HttpOnly; SameSite=Lax` cookie (`Secure` enabled outside local HTTP dev).
  - Endpoints: `POST /api/v1/auth/refresh`, `POST /api/v1/auth/logout`, `POST /api/v1/auth/logout-all`.
- **REST standards & observability readiness (`shared`, `catalog`, `ordering`):**
  - `PageResponse<T>` wrapper in `shared`.
  - Search, filtering, sorting, and pagination on `GET /api/v1/products` and `GET /api/v1/orders`.
  - `springdoc-openapi` OpenAPI 3 spec (`/v3/api-docs`) & Swagger UI (`/swagger-ui.html`) documenting `ProblemDetail` errors.
  - `CorrelationIdFilter` (`X-Correlation-Id` response header + SLF4J MDC).
- **Frontend (`frontend/` — Next.js 16):**
  - Silent refresh auth flow (access token in memory, no `localStorage` JWT).
  - Customer Store: search bar, category/price/in-stock filters, pagination, `/products/[id]`, cancel & edit controls on `/orders/[orderId]`.
  - **Admin Lite (`/admin`):** `ADMIN`-gated panel for product CRUD, stock `IN`/`ADJUSTMENT` movements, and order status transitions (`CONFIRMED → PICKING → ...`).
- **Verification:**
  - `OrderLifecycleConcurrencyTests` (double-cancel, cancel vs edit, edit vs checkout races).
  - `AuthRefreshSecurityTests` (rotation, reuse detection revoking family, logout).
  - `Phase1CoreCommerceE2eTests` (full lifecycle + cutoff + Invariant I2).

### Explicitly out of scope (deferred)
- **Payment processing & payment timeouts:** deferred to **Phase 4** (Saga / Outbox). No mock payment tables or endpoints in Phase 1.
- **Multi-location warehouse stock, picking/packing task assignment, barcode sim, RabbitMQ:** **Phase 2**.
- **Delivery slots, drivers, routing, WebSocket live tracking:** **Phase 3**.
- **Transactional Outbox, Kafka, `ADR-005`, Saga orchestration:** **Phase 4**.
- **Redis caching, k6 load testing, OpenTelemetry/Prometheus/Grafana, Kubernetes, AWS:** **Phase 5**.

---

## 3. Architecture Overview

```mermaid
flowchart LR
    UI["Next.js 16 (Customer Store + /admin)"] -->|"BFF /api/v1 + HttpOnly Refresh Cookie"| FLT["CorrelationIdFilter + Spring Security 7"]

    subgraph APP["GrocerFlow Modular Monolith (Spring Boot 4.2 / Modulith 2.2)"]
        FLT --> ID["identity (15m JWT + Refresh Rotation)"]
        FLT --> CAT["catalog (Search / Filter / Pagination)"]
        FLT --> INV["inventory (Reserve / Release / Delta)"]
        FLT --> ORD["ordering (Cancel / Delta Edit / State Machine)"]
        ORD -->|"CatalogApi"| CAT
        ORD -->|"InventoryApi (productId ASC, same TX)"| INV
        ID --> SH["shared (PageResponse + ProblemDetail + MDC)"]
        CAT --> SH
        INV --> SH
        ORD --> SH
    end

    ID --> PG[("PostgreSQL 17 + Flyway V1-V5")]
    CAT --> PG
    INV --> PG
    ORD --> PG
```

---

## 4. Core Business Workflows (W6–W9)

### W6 — Order Cancellation & Atomic Release
```text
POST /api/v1/orders/{orderId}/cancel  (body: { reason })
1. Load order WITH PESSIMISTIC_WRITE row lock.
2. Verify ownership (order.customerId == currentUser.id OR role == ADMIN) -> 403 otherwise.
3. Verify status allows cancellation (PENDING or CONFIRMED) -> 409 Conflict if PICKING or later (cutoff) or already CANCELLED.
4. In the SAME database transaction, call InventoryApi.releaseForOrder(orderId, "CANCEL:" + orderId):
   a. Fetch ACTIVE reservations for orderId ordered by productId ASC.
   b. Execute conditional UPDATE per reservation:
      UPDATE reservations
         SET status = 'RELEASED', released_at = now()
       WHERE id = :id AND status = 'ACTIVE'
      (If updated rows != 1, abort/rollback — prevents double release.)
   c. Increment stock (quantity_on_hand + qty, version = version + 1, updated_at = now()).
   d. Append stock_movements row: type = 'RELEASE', quantity_delta = +qty, reference = 'CANCEL:<orderId>'.
5. Transition order status -> CANCELLED, increment orders.version, touch updated_at.
6. Append order_status_history (status = 'CANCELLED', reason, actor_id, actor_role).
7. Return 200 OK with updated OrderResponse.
```

### W7 — Delta-Based Order Modification Before Cutoff (Picnic Pricing Model)
```text
PATCH /api/v1/orders/{orderId}/items  (header: If-Match or body: expectedVersion, items: [{ productId, quantity }])
1. Load order WITH PESSIMISTIC_WRITE row lock.
2. Verify ownership -> 403 otherwise.
3. Verify status == CONFIRMED -> 409 Conflict if PICKING or later (cutoff) or CANCELLED.
4. Verify orders.version == expectedVersion -> 409 Conflict (stale UI edit / lost update protection).
5. Compute normalized desired map (productId -> newQty) and deltas (newQty - oldQty).
   - Reject if resulting order has 0 items -> 400 Bad Request (direct caller to Cancel endpoint).
   - Enforce per-item max quantity (99).
6. Picnic pricing rule:
   - New item or delta > 0: validate product exists & isActive via CatalogApi; snapshot live catalog unit_price.
   - Unchanged or delta < 0: keep existing snapshotted order_items.unit_price.
   - newQty == 0: remove item from order_items.
7. Call InventoryApi.adjustReservationsForOrder(orderId, deltas, "ORDER_MOD:" + orderId) sorted by productId ASC in the SAME TX:
   - delta > 0: conditional stock decrement (quantity_on_hand >= delta, version + 1), upsert/reactivate reservation row (+delta, status = 'ACTIVE', released_at = NULL), append OUT movement (-delta).
   - delta < 0: increment stock (+|delta|, version + 1), decrement reservation row (or mark RELEASED with released_at = now() if remaining == 0), append RELEASE movement (+|delta|).
   - Any insufficient/missing stock rolls back the ENTIRE transaction -> 409 Conflict (previous order intact).
8. Recompute orders.total_amount (enforce Order.MAX_TOTAL_AMOUNT -> 400 if exceeded), increment orders.version, touch updated_at.
9. Append order_status_history entry noting modification reason + actor_id + actor_role.
10. Return 200 OK with updated OrderResponse and new ETag/version.
```

### W8 — Auth Refresh Rotation & Reuse Detection
```text
POST /api/v1/auth/login | /register:
- Issue 15-min HS256 access token in JSON body (frontend holds in React memory only).
- Create cryptographically random opaque refresh token, store SHA-256 hash in refresh_tokens with new family_id, set HttpOnly; SameSite=Lax cookie (Secure outside dev).

POST /api/v1/auth/refresh:
- Read refresh token from HttpOnly cookie; hash with SHA-256 and look up row WITH PESSIMISTIC_WRITE.
- If missing or expired -> 401 Unauthorized (clear cookie).
- If already revoked_at IS NOT NULL (REUSE DETECTED) -> revoke ALL tokens in the same family_id, clear cookie, return 401 Unauthorized.
- Otherwise: revoke old token (set revoked_at, replaced_by_id), insert new token in same family_id, issue fresh 15-min access token + new HttpOnly cookie.

POST /api/v1/auth/logout:
- Revoke current token family (or token), clear cookie, return 204 No Content.

POST /api/v1/auth/logout-all (authenticated):
- Revoke all active refresh_tokens for currentUser.id(), clear cookie, return 204 No Content.
```

### W9 — Search, Filtering, Pagination & Admin Lite
- `GET /api/v1/products?categoryId=&q=&minPrice=&maxPrice=&inStockOnly=&includeInactive=&page=0&size=20&sort=name,asc` returns `PageResponse<ProductResponse>`.
  - `q` matches case-insensitive `name` or `sku` substring.
  - `includeInactive=true` remains `ADMIN`-only or strictly guarded as in Phase 0.
- `GET /api/v1/orders?status=&customerId=&page=0&size=20&sort=createdAt,desc` returns `PageResponse<OrderResponse>`.
  - Customers remain strictly scoped to their own orders (`403` on foreign `customerId`).
- `/admin` (Next.js):
  - Redirects/blocks non-`ADMIN` users.
  - Tabs: **Products** (create/edit/deactivate/activate), **Inventory** (initialize stock, post `IN`/`ADJUSTMENT` movements, view ledger), **Orders** (list/filter by status, transition `CONFIRMED → PICKING → PACKED → OUT_FOR_DELIVERY → DELIVERED`, cancel).

---

## 5. Failure Scenarios (F11–F16, extending Phase 0 F1–F10)

| # | Scenario | Required Behavior |
|---|---|---|
| **F11** | Concurrent double-cancel on the same order | `PESSIMISTIC_WRITE` on `orders` + conditional `UPDATE reservations ... WHERE status = 'ACTIVE'` guarantees **exactly one** `RELEASE` movement; second request gets `409 Conflict` |
| **F12** | Concurrent cancel and modify on the same order | Serialized by `orders` row lock; second request observes `CANCELLED` or stale `version` and fails with `409 Conflict` |
| **F13** | Cancel or modify attempted after `PICKING` cutoff | Rejected with `409 Conflict`; stock, reservations, and `order_items` untouched |
| **F14** | Order edit increases qty on scarce SKU while another checkout races | Atomic conditional `UPDATE` prevents overselling; losing TX rolls back fully with `409 Conflict` |
| **F15** | Stolen refresh token replayed after legitimate rotation | Reuse detection revokes the entire `family_id`, clears cookie, and returns `401 Unauthorized` |
| **F16** | Order edit reduces every item to quantity `0` | Rejected with `400 Bad Request` instructing caller to use `/cancel` |

---

## 6. Phase 1 API Delta

| Access | Method & Path | Purpose |
|---|---|---|
| Public (cookie) | `POST /api/v1/auth/refresh` | Rotate refresh token cookie & issue new 15m access token |
| Public (cookie) | `POST /api/v1/auth/logout` | Revoke current refresh token & clear cookie |
| Authenticated | `POST /api/v1/auth/logout-all` | Revoke all refresh tokens for current user |
| Public | `GET /api/v1/products` | Enhanced: `q`, `minPrice`, `maxPrice`, `inStockOnly`, `page`, `size`, `sort` → `PageResponse` |
| `CUSTOMER` / `ADMIN` | `GET /api/v1/orders` | Enhanced: `status`, `page`, `size`, `sort` → `PageResponse` |
| `CUSTOMER` / `ADMIN` | `POST /api/v1/orders/{orderId}/cancel` | Cancel order before `PICKING` cutoff; release stock atomically |
| `CUSTOMER` / `ADMIN` | `PATCH /api/v1/orders/{orderId}/items` | Delta edit before `PICKING` cutoff (Picnic pricing + `expectedVersion`/`If-Match`) |
| `ADMIN` | `POST /api/v1/orders/{orderId}/transition` | Advance order lifecycle status (`PICKING`, `PACKED`, `OUT_FOR_DELIVERY`, `DELIVERED`) |
| Public | `GET /v3/api-docs`, `/swagger-ui.html` | OpenAPI 3 specification & Swagger UI |

---

## 7. Phase 1 ERD Delta (Flyway `V4` & `V5`)

### `V4__phase1_order_lifecycle.sql` (`ordering` module)
- `orders`:
  - Add `version BIGINT NOT NULL DEFAULT 0`
  - Add `updated_at TIMESTAMPTZ NOT NULL DEFAULT now()`
  - Expand `CHECK (status IN ('PENDING','CONFIRMED','PICKING','PACKED','OUT_FOR_DELIVERY','DELIVERED','CANCELLED'))`
- `order_status_history`:
  - Expand `CHECK (status IN ('PENDING','CONFIRMED','PICKING','PACKED','OUT_FOR_DELIVERY','DELIVERED','CANCELLED'))`
  - Add `actor_id BIGINT NULL` (plain cross-module ref to `identity.users`, no FK per `ADR-003`)
  - Add `actor_role VARCHAR(20) NULL CHECK (actor_role IS NULL OR actor_role IN ('CUSTOMER','ADMIN','SYSTEM'))`
- Optional note on `reservations`: existing schema (`UNIQUE(order_id, product_id)`, `status IN ('ACTIVE','RELEASED')`, `released_at`, partial active index) already supports both cancellation release and delta modification without DDL changes.

### `V5__create_refresh_tokens.sql` (`identity` module)
```sql
CREATE TABLE refresh_tokens (
    id              BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    user_id         BIGINT       NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    family_id       UUID         NOT NULL,
    token_hash      VARCHAR(64)  NOT NULL UNIQUE,
    expires_at      TIMESTAMPTZ  NOT NULL,
    revoked_at      TIMESTAMPTZ  NULL,
    replaced_by_id  BIGINT       NULL REFERENCES refresh_tokens(id),
    created_at      TIMESTAMPTZ  NOT NULL DEFAULT now()
);

CREATE INDEX idx_refresh_tokens_user_id   ON refresh_tokens (user_id);
CREATE INDEX idx_refresh_tokens_family_id ON refresh_tokens (family_id);
CREATE INDEX idx_refresh_tokens_expires_at ON refresh_tokens (expires_at);
```
