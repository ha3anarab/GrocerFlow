# GrocerFlow — Phase 0 Plan (Foundation)

- **Window:** 2026-11-30 → 2026-12-15 (2-week build, Week 1 of the project)
- **Status:** live plan (updated 2026-12-20)
- **Note:** the owner keeps a private working copy of this plan (with personal scheduling details) in their workspace; this is the project-facing version.

## Project facts

- **GrocerFlow** — End-to-End Grocery Fulfillment & Logistics Platform (Next.js frontend + Java backend)
- **Location:** repository root (this project)
- **Stack:** Java 21 · Spring Boot · PostgreSQL (+Flyway) · Next.js/TypeScript · Modular Monolith (Spring Modulith) · Docker Compose
- **Deliberately deferred until real need** (see [decision-record.md](../requirements/decision-record.md) §3): Microservices, MongoDB, WebFlux, Kubernetes, Terraform, Redis (Phase 5), Kafka (Phase 4), RabbitMQ (Phase 2 workers), AWS (Phase 5).

## Phase 0 objective

Build the **first vertical slice** of the real product — NOT the whole project:

```
Customer selects a product → adds to cart → submits an order
→ inventory is reserved atomically → order is confirmed
```

Modules touched: Identity (light), Catalog, Inventory, Ordering + shared infra (PostgreSQL, Flyway, security skeleton).

## Readiness (pre-start)

| # | Item | Status (2026-12-02) |
|---|---|---|
| P1 | JDK 21 installed + `./mvnw` runs on it | ✅ verified 2026-12-04 (`21.0.13.1`, `./mvnw -v` green) |
| P2 | Spring Boot version 4.2.0 skeleton| ✅ decided 2026-12-04: **Spring Boot 4.2.0 + Spring Modulith 2.2.0** |
| P3 | Repo visibility (public = portfolio signal; private = safety) | ✅ decided 2026-12-04: **public** GitHub repo |
| P4 | Docker Desktop running (PostgreSQL + backend containers) | ✅ verified 2026-12-04 (Docker Desktop 29.10.1 + Compose v5.8.1) |
| P5 | Node.js (Next.js, D11) | ✅ v22.18.0 |
| P6 | `./mvnw` wrapper (no global Maven) | ✅ verified 2026-12-04 (Apache Maven 3.10.2) |

## Daily schedule

> D1–D14 are referenced by day-code throughout the docs (`D2` = this plan's day 2, etc.).

| Date | Day | Task | Output | Status |
|------|-----|------|--------|--------|
| 2026-11-30 | Mon | **D1: Domain analysis & use cases** — modules, roles, business workflows, MVP scope, failure scenarios → `docs/requirements/product-requirements.md` | Requirements v1 | ✅ 2026-11-30 |
| 2026-12-01 | Tue | **D2: ERD design** — core entities, cardinality, unique/check constraints, index strategy → `docs/requirements/erd.md`; resolve product-requirements §8 | Database design v1 | ✅ 2026-12-02 (done one day late, shift day) |
| 2026-12-03 | Thu | **D3: GitHub + Maven + Spring Boot** — decide Boot version + visibility (P2/P3), `git init` + gh repo, modular package skeleton (catalog/inventory/ordering/shared), pin versions | Runnable backend skeleton (`./mvnw test` green) | ✅ 2026-12-04 |
| 2026-12-04 | Fri | **D4: PostgreSQL + Flyway + Docker Compose** — compose (pg + backend), first migration `V1`, healthcheck | Infra up, Flyway migration runs | ✅ 2026-12-04 |
| 2026-12-05 | Sat | **D5: Catalog & Inventory design + first APIs** — Product/Category/Stock entities, first endpoints | First APIs | ✅ 2026-12-13 |
| 2026-12-06 | Sun | **D6: Rest & review** (light) — review week 1, notes, blockers | — | ⏳ |
| 2026-12-07 | Mon | **D7: Product & Stock implementation** — create/read/update + soft deactivate/activate, stock increase/decrease, movement history | Product management capability | ✅ 2026-12-15 |
| 2026-12-08 | Tue | **D8: Order implementation** — Order/OrderItem/StatusHistory, place-order API | Order submission | ✅ 2026-12-18 |
| 2026-12-10 | Thu | **D9: Transaction & locking** — atomic stock reservation (conditional update first; document optimistic vs pessimistic trade-off) → ADR-004 | Stock reservation works | ✅ 2026-12-20 |
| 2026-12-11 | Fri | **D10: Concurrency test** — two simultaneous orders for the last item → exactly one succeeds; written as a failing-then-fixed test | Overselling prevented (tested) | ✅ 2026-12-20 |
| 2026-12-12 | Sat | **D11: Next.js Customer Store** — product list, cart, order form | First UI | ✅ 2026-12-20 |
| 2026-12-13 | Sun | **D12: Frontend ↔ Backend integration** — full order flow from UI | Complete order flow | ✅ 2026-12-20 |
| 2026-12-14 | Mon | **D13: Security & validation** — auth skeleton (customer login), request validation, basic authorization | First access control | ✅ 2026-12-20 |
| 2026-12-15 | Tue | **D14: Integration tests & README** — tests for main flows, English README + architecture sketch | **Milestone 1 — v1 runnable** | ✅ 2026-12-20 |

### Open design decisions (to resolve when implementing)

- **D9 (ADR-004) — Reservation failure handling:** ✅ resolved 2026-12-20 — full single-transaction rollback + `409 Conflict` (cart preserved, no `CANCELLED` row persisted); atomic conditional `UPDATE` with `version = version + 1` and `productId ASC` ordering. See [ADR-004](../adr/004-inventory-reservation-strategy.md).
- **D13 (ADR-006) — Customer identity:** ✅ resolved 2026-12-20 — stateless HS256 JWT (`identity` module, `CUSTOMER`/`ADMIN` RBAC), `customerId` derived from authenticated principal, ownership checks across carts/orders/idempotency keys. See [ADR-006](../adr/006-authentication-and-authorization.md).

## Milestone 1 — definition of done (by 2026-12-15)

- [x] GitHub repo with clean structure + English README
- [x] Spring Boot 4.2.0 + Java 21
- [x] PostgreSQL + Flyway (no `ddl-auto=update`)
- [x] Docker Compose (pg + backend)
- [x] Catalog API (products, categories)
- [x] Inventory API (stock, reservation)
- [x] Order API (place order, status)
- [x] **Atomic stock reservation** — concurrent double-order test passes
- [x] Next.js Customer Store (basic): browse → cart → place order
- [x] Integration tests for the main flows
- [x] ADR-001…003 written ([`docs/adr/`](../adr/README.md))

## Engineering standards

See [decision-record.md](../requirements/decision-record.md) §4 (feature cycle, git conventions, AI rule).

## Phase 0 test scenarios

1. Two concurrent orders for the last unit of a product → exactly one succeeds.
2. Resubmitting the same order (duplicate request) → handled idempotently.
3. Cancel after reservation → stock released (if time allows; otherwise Phase 1).

## After Phase 0 (not yet scheduled day-by-day)

| Phase | Content | Est. |
|-------|---------|------|
| 1 — Core Commerce | Ordering complete (cancel/change, state machine), Customer Store full, Auth, E2E tests | 2–3 weeks |
| 2 — Warehouse | Picking/Packing, task assignment, barcode sim, **RabbitMQ**, retry + DLQ | 2–3 weeks |
| 3 — Logistics | Delivery slots, drivers, routes, WebSocket tracking, driver sim | 2–3 weeks |
| 4 — Distributed | **Outbox pattern, Kafka**, Saga, idempotent consumers, replay, consistency | 3 weeks |
| 5 — Performance & Production | Redis, k6 load tests, query optimization, observability (Actuator/Prometheus/Grafana), Docker/CI/CD, **Kubernetes + AWS** | 3–4 weeks |
| 6 — Portfolio & Interview | Frontend polish, architecture docs + ADRs, demo video, CV, mock interviews | 2 weeks |

## Rules

- Each session produces ≥1 of: runnable code / runnable test / doc / ADR / measured result.
- Evidence-based DONE. No scope creep: features outside the vertical slice wait in the backlog.
- Phase gate at 2026-12-15 is **progress-based**: if the vertical slice isn't solid, carry over — no calendar-based success claims.
