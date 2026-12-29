# GrocerFlow — Phase 1 Execution Plan (Core Commerce)

- **Window:** `2026-12-25 → 2027-01-10` (14 build sessions, Wednesdays FREE)
- **Status:** ACTIVE — `P1-D8` complete (`2026-12-29`)
- **Predecessor:** [phase0-plan.md](phase0-plan.md) (Milestone 1 COMPLETE & pushed, `65/65` backend tests green)
- **Architecture & Requirements:** [phase1-requirements.md](../requirements/phase1-requirements.md) · [ADR-007](../adr/007-order-lifecycle-cancellation-and-delta-modification.md) · [ADR-008](../adr/008-refresh-token-rotation-and-cookie-hardening.md)

---

## Daily Schedule (P1-D1 → P1-D14)

> Shift rhythm respected: **Sun/Mon/Tue** `17:30–18:45` · **Thu/Fri** `09:30–10:45` · **Sat** `17:30–18:30` · **Wed = shift day (zero learning)**.

| Code | Date | Day | Focus | Deliverable | Status |
|---|---|---|---|---|---|
| **P1-D1** | 2026-12-25 | Fri | Phase 1 Requirements, ERD delta, `ADR-007`, `ADR-008`, plan | Locked Phase 1 docs in `docs/` | **DONE (2026-12-25)** |
| **P1-D2** | 2026-12-27 | Sun | Flyway `V4` + full `OrderStatus` state machine + `actor_id/role` audit | Green migration + state-machine unit tests | **DONE (2026-12-26; 77/77 tests green)** |
| **P1-D3** | 2026-12-28 | Mon | `InventoryApi.releaseForOrder` (`productId ASC`, conditional update, `RELEASE` movement) | Release unit/integration tests + Invariant I2 proof | **DONE (2026-12-26; 84/84 tests green)** |
| **P1-D4** | 2026-12-29 | Tue | `POST /orders/{id}/cancel` + `POST /orders/{id}/transition` (Admin cutoff) | APIs + cutoff rejection test (`PICKING` → `409`) | **DONE (2026-12-28; 92/92 tests green)** |
| — | 2026-12-30 | Wed | **REST (shift day)** | — | — |
| **P1-D5** | 2026-12-31 | Thu | `InventoryApi.adjustReservationsForOrder` (delta logic, single TX) | Positive/negative/zero delta tests + full rollback | **DONE (2026-12-28; 101/101 tests green)** |
| **P1-D6** | 2027-01-01 | Fri | `PATCH /orders/{id}/items` (Picnic pricing + `expectedVersion` / `If-Match`) | API + stale-version `409` test | **DONE (2026-12-28; 109/109 tests green)** |
| **P1-D7** | 2027-01-02 | Sat | `OrderLifecycleConcurrencyTests` | Double-cancel, cancel vs edit, edit vs checkout proofs + **ADR-007 Interview Q&A file** (`QA - GrocerFlow Order Lifecycle, Cancellation & Delta Editing (P1-D2 to P1-D7)`) in Second Brain | **DONE (2026-12-29; 117/117 tests green + ADR-007 Q&A)** |
| **P1-D8** | 2027-01-03 | Sun | Flyway `V5` (`refresh_tokens`) + `RefreshTokenService` (rotation + reuse detection) | Service unit/integration tests | **DONE (2026-12-29; 139/139 tests green)** |
| **P1-D9** | 2027-01-04 | Mon | `/auth/refresh`, `/auth/logout`, `/auth/logout-all` + `HttpOnly` cookie | `AuthRefreshSecurityTests` green | TODO |
| **P1-D10** | 2027-01-05 | Tue | `PageResponse<T>`, catalog search/filter/sort, order filter/pagination, `X-Correlation-Id` | Integration tests for filters/paging/MDC header | TODO |
| — | 2027-01-06 | Wed | **REST (shift day)** | — | — |
| **P1-D11** | 2027-01-07 | Thu | `springdoc-openapi` OpenAPI 3 + Swagger UI + `ProblemDetail` schemas | Live `/swagger-ui.html` & `/v3/api-docs` | TODO |
| **P1-D12** | 2027-01-08 | Fri | Frontend: silent refresh (memory access token), search/filter/paging, `/products/[id]` | UI + `npm run lint && npm run build` green | TODO |
| **P1-D13** | 2027-01-09 | Sat | Frontend: Cancel & Edit order on `/orders/[orderId]` + `/admin` Lite console | Full customer + admin flows verified in browser | TODO |
| **P1-D14** | 2027-01-10 | Sun | `Phase1CoreCommerceE2eTests` + live browser walkthrough + README update | **Milestone 2 — Core Commerce complete** | TODO |

---

## Milestone 2 — Definition of Done (by 2027-01-10)

- [x] Flyway `V4__phase1_order_lifecycle.sql` and `V5__create_refresh_tokens.sql` applied cleanly (`ddl-auto=validate`)
- [x] Full `OrderStatus` state machine implemented and unit-tested (`PENDING` → `CONFIRMED` → `PICKING` → `PACKED` → `OUT_FOR_DELIVERY` → `DELIVERED`, plus `CANCELLED`)
- [x] `POST /api/v1/orders/{orderId}/cancel` releases reservations atomically with `RELEASE` movement (Invariant I2 holds)
- [x] `PATCH /api/v1/orders/{orderId}/items` implements delta adjustment, **Picnic pricing rule**, and optimistic `version` / `If-Match` check
- [x] Cutoff enforced: cancel & edit rejected with `409 Conflict` once order reaches `PICKING`
- [x] `OrderLifecycleConcurrencyTests` pass (double-cancel, cancel vs edit, edit vs checkout)
- [ ] `ADR-008` implemented: 15m in-memory access token + 7d `HttpOnly` refresh cookie + SHA-256 DB storage + rotation & reuse detection
- [ ] `PageResponse<T>` pagination, search, filtering, and sorting live on `/api/v1/products` and `/api/v1/orders`
- [ ] `X-Correlation-Id` filter populates MDC and echoes header on every response
- [ ] `springdoc-openapi` Swagger UI (`/swagger-ui.html`) documents endpoints and `ProblemDetail` errors
- [ ] Next.js Customer Store (search/filter/paging, `/products/[id]`, cancel/edit order, silent refresh) and `/admin` Lite pass `lint` + `build` + live E2E checks
- [ ] `Phase1CoreCommerceE2eTests`, `ModularityTests`, and GitHub Actions CI pass; `ADR-007` and `ADR-008` marked `accepted`; `README.md` updated

---

## Phase 1 Test Matrix

| Test Suite | Proves |
|---|---|
| `OrderStateMachineTests` (extended) | All legal & illegal transitions incl. cutoff boundary (`CONFIRMED` vs `PICKING`) |
| `InventoryReleaseAndDeltaTests` | `releaseForOrder`, positive/negative/zero delta, Invariant I2 ledger sum, full rollback on shortage |
| `OrderLifecycleConcurrencyTests` | F11 double-cancel (1 `RELEASE`), F12 cancel vs edit race, F14 edit vs checkout scarce-SKU race |
| `AuthRefreshSecurityTests` | F15 rotation + reuse detection revoking family, logout & logout-all, expired cookie `401` |
| `CatalogAndOrderQueryApiTests` | Search `q`, price/in-stock filters, sorting, pagination bounds, IDOR scope |
| `Phase1CoreCommerceE2eTests` | Register → browse/filter → checkout → edit (Picnic pricing) → cancel → verify stock & ledger → cutoff test |
