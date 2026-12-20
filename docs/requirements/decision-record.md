# GrocerFlow — Project Decision Record

- **Status:** v1 (2026-12-02) — project-facing record of the owner's final GrocerFlow decision (2026-11-29)
- **Purpose:** make every reference from [product-requirements.md](product-requirements.md) resolvable inside this repository. This is the **condensed project copy**; the owner keeps the full working document in their private workspace (it stays out of the public repo).

## 1. Project definition

**GrocerFlow** — an End-to-End Grocery Fulfillment & Logistics Platform. Full platform: Next.js frontend + Java backend. Built as the **flagship portfolio project** of the migration path, deliberately shaped around the domain of the target roles (grocery e-commerce: logistics / warehouse / store).

## 2. Stack decisions (2026-11-29)

| Decision | Value | Note |
|---|---|---|
| Language / runtime | Java 21 | |
| Framework | Spring Boot 4.2.0 + Spring Modulith 2.2.0 | Pinned at D3 (Spring Boot 4.2.0 chosen) |
| Database | PostgreSQL + Flyway (no `ddl-auto`) | ADR-002 |
| Architecture | **Modular Monolith** (Spring Modulith) | ADR-001, ADR-003 |
| Frontend | Next.js / TypeScript | |
| Infra | Docker Compose (pg + backend) | |

## 3. Deliberately deferred (until real need)

Microservices · MongoDB · WebFlux · Kubernetes · Terraform · Redis (→ Phase 5) · Kafka (→ Phase 4) · RabbitMQ (→ Phase 2 workers) · AWS (→ Phase 5).

**Not planned at all:** microservices as a starting point, MongoDB, WebFlux, Terraform.

## 4. Engineering standards (apply to every feature)

**Feature cycle:** 1) problem + business requirement → 2) possible solutions → 3) choose + record **ADR** → 4) API & data design → 5) implement → 6) test → 7) code review → 8) document.

**Git:** small meaningful commits · Conventional Commits (`feat(inventory): …`, `test(ordering): …`) · short-lived feature branches · PR even when working solo · tests must pass before merge · English README + ADRs.

**AI rule:** AI may analyze, design, generate and review — but **every feature must be explainable and defendable by the owner** (e.g. "why a conditional update here, what is the throughput cost, when would optimistic locking be better"). If the owner can't answer, the feature is not done.

## 5. Phase 0 test scenarios

1. Two concurrent orders for the last unit of a product → **exactly one succeeds**.
2. Resubmitting the same order (duplicate request) → handled **idempotently**.
3. Cancel after reservation → **stock released** (if time allows; otherwise Phase 1).

## 6. ADR sequence

- ADR-001 Modular Monolith — **accepted** (this record)
- ADR-002 PostgreSQL as primary DB — **accepted** (this record)
- ADR-003 Module boundaries & data ownership — **accepted** (this record)
- ADR-004 Inventory reservation strategy — **accepted** (2026-12-20)
- ADR-005 Event publishing — Phase 4
- ADR-006 Authentication & authorization — **accepted** (2026-12-20)

Full ADRs: [`docs/adr/`](../adr/README.md).

## 7. Phases

Phase 0 (Foundation, vertical slice) → 1 Core Commerce → 2 Warehouse → 3 Logistics → 4 Distributed → 5 Performance & Production → 6 Portfolio & Interview. Day-by-day for Phase 0: [`docs/plan/phase0-plan.md`](../plan/phase0-plan.md).
