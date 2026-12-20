# GrocerFlow — Product Requirements v1 (Phase 0)

- **Status:** v1 — D1 deliverable (2026-11-30); reference map added 2026-12-02
- **Scope:** Domain analysis, roles, workflows, MVP scope, failure scenarios
- **Out of scope for v1:** see §7 (backlog)
- **Job context:** flagship portfolio project; target roles = Picnic (NL) Logistics / Warehouse / Store Java engineering

## 0. Document references

Every reference used in this document resolves to a file in this repository:

| Reference | Document |
|-----------|----------|
| D1 (this document) | `docs/requirements/product-requirements.md` |
| D2 | [erd.md](erd.md) |
| Day codes **D1–D14** | [docs/plan/phase0-plan.md](../plan/phase0-plan.md) |
| Decision record (§2 stack, §3 deferred backlog) | [decision-record.md](decision-record.md) |
| **ADR-001 / 002 / 003** | [docs/adr/](../adr/README.md) |
| **ADR-004** (reservation strategy) | [004-inventory-reservation-strategy.md](../adr/004-inventory-reservation-strategy.md) — accepted 2026-12-20 |
| **ADR-006** (auth & authorization) | [006-authentication-and-authorization.md](../adr/006-authentication-and-authorization.md) — accepted 2026-12-20 |
| Milestone 1 | [docs/plan/phase0-plan.md](../plan/phase0-plan.md) § Milestone 1 |

---

## 1. Problem statement

Grocery e-commerce fails on **physical constraints**, not on CRUD. A digital cart can promise what the warehouse cannot deliver: stock that was reserved by another customer, substitutions the customer never agreed to, delivery slots that no driver can fill, or an order that dies halfway between payment and picking with no trace.

GrocerFlow is a fulfilment platform that treats **inventory truth, order state, and delivery commitments as first-class concerns** — the exact problems a grocery logistics engineer solves daily.

## 2. Personas / roles

| Role | Description | Auth (Phase 0) |
|------|-------------|----------------|
| **Customer** | Browses catalog, builds cart, places orders, tracks status | ✅ D13 (stateless HS256 JWT, `CUSTOMER` role) |
| **Store associate** | Picks/packs orders, handles substitutions, marks stock movements | Phase 2 |
| **Warehouse operator** | Manages inbound stock, replenishment, slot capacity | Phase 2 |
| **Driver** | Accepts route, delivers, confirms handover | Phase 3 |
| **Ops / Admin** | Watches order flow, resolves failures, manages catalog & prices | ✅ D13 (stateless HS256 JWT, `ADMIN` role) |

Phase 0 implements **Customer** end-to-end and leaves the other roles as documented-but-unbuilt.

## 3. Modules (modular monolith — Spring Modulith boundaries)

| Module | Owns | Phase 0? |
|--------|------|----------|
| **identity** | users, roles, JWT auth | ✅ D13 |
| **catalog** | products, categories, prices | ✅ D5/D7 |
| **inventory** | stock levels, reservations, movement history | ✅ D5/D7/D9 |
| **ordering** | cart, order, order items, status history | ✅ D8 |
| **shared** | base entities, error model (event publishing deferred to Phase 4 / ADR-005) | ✅ |

**Data ownership rule (→ ADR-003):** a module reads another module's data only through its API — never via foreign keys across module-owned tables.

## 4. Core business workflows

### W1 — Browse & cart (Phase 0)
Customer → catalog (products by category) → add to cart (soft cart; stock availability is enforced at place-order time in W2, not on add-to-cart) → cart holds line items with price snapshot.

### W2 — Place order (Phase 0 — the vertical slice)
```
cart submitted
→ validate cart (non-empty, items still sellable)
→ reserve stock atomically per line item (conditional update, no overselling)
→ create order (state: PENDING → CONFIRMED)
→ persist status history
→ (Phase 1+) publish OrderPlaced event
```
Reservation and order creation commit in **one transaction**. If any line fails to reserve → whole order rejected, nothing partial.

### W3 — Stock movement (Phase 0)
Every change to stock level writes a movement row: `type (IN/OUT/ADJUSTMENT/RELEASE)`, `quantity_delta`, `reference (order id / manual)`, `occurred_at`. Stock level must always equal the sum of movements (invariant, tested).

### W4 — Order state machine (Phase 0 minimal)
`PENDING → CONFIRMED → (Phase 1) PICKING → PACKED → OUT_FOR_DELIVERY → DELIVERED`
`PENDING → CANCELLED` · `CONFIRMED → CANCELLED` (Phase 1: releases reservation)
Phase 0 ships only `PENDING`, `CONFIRMED`, `CANCELLED(reject path)`.

### W5 — Failure & recovery (Phase 0)
Duplicate submit → idempotent: same order request returns the existing order, does not double-reserve.
Concurrent last-unit race → exactly one order wins (tested at D10).

## 5. MVP scope — Phase 0 (2026-11-30 → 12-15)

**In:**
- Catalog API: products (create/read/update/soft deactivate-activate), categories (create/read/update)
- Inventory API: stock get, stock adjust, reservation on order
- Ordering API: create cart/add item/place order/order status
- Atomic stock reservation (conditional UPDATE — ADR-004 at D9)
- Concurrency test: two simultaneous orders, last unit → exactly one succeeds
- PostgreSQL + Flyway migrations (no `ddl-auto`)
- Next.js customer store: browse → cart → place order (English UI)
- Integration tests for the happy path + race + duplicate-submit

**Explicitly out (backlog):** see §7.

## 6. Failure scenarios (must be reasoned about, not just coded)

| # | Scenario | Required behavior | Phase |
|---|----------|-------------------|-------|
| F1 | Two customers order the last unit simultaneously | exactly one `CONFIRMED`, other rejected cleanly (409/422), stock never negative | **0 (D10)** |
| F2 | Duplicate submit (retry, double-click) | idempotent — one order, one reservation | **0 (D8)** |
| F3 | Reservation succeeds, order insert fails | single transaction → rollback, stock untouched | **0 (D9)** |
| F4 | Product deactivated while in cart | order rejected with clear error, cart preserved | 0 (D7) |
| F5 | Cancel after reservation | stock released back, movement `RELEASE` written | 1 |
| F6 | Payment timeout (if payment added) | order expires, reservation released | 1+ |
| F7 | Picked quantity < ordered (substitution/shortage) | partial fulfill + customer notification | 2 |
| F8 | Delivery slot overbooked | slot capacity check at booking | 3 |
| F9 | Event consumer processes twice | idempotent consumer + outbox | 4 |
| F10 | DB down mid-order | request fails without partial state; retriable | 0 (implicit via tx) |

## 7. Backlog (deliberately deferred — [decision-record.md](decision-record.md) §3)

Auth & roles (D13 skeleton only) · payment · cancel/change with reservation release (Phase 1) · state machine full (Phase 1) · picking/packing + RabbitMQ (Phase 2) · drivers/routes/WebSocket (Phase 3) · outbox/Kafka/Saga (Phase 4) · Redis/k6/observability/K8s/AWS (Phase 5) · microservices, MongoDB, WebFlux, Terraform — **not planned at all**.

## 8. Open questions for D2 (ERD)

- Price storage: snapshot on order item vs live join to catalog? (recommend: snapshot)
- Stock uniqueness: one stock row per product (single warehouse) vs per location? (recommend: single location in Phase 0, `location_id` column reserved)
- Reservation as separate table vs conditional UPDATE on stock? (ADR-004, D9 — ERD must leave room for both)

## 9. Success criteria (links to Milestone 1)

Repo runnable · `./mvnw test` green · compose up (pg + backend) · catalog/inventory/order APIs live · concurrent double-order test passes · Next.js store completes a real order flow · ADR-001…003 written.
