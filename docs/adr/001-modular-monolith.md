# ADR-001 — Modular Monolith (Spring Modulith)

- **Status:** accepted
- **Date:** 2026-11-29

## Context

GrocerFlow has several naturally bounded contexts (catalog, inventory, ordering, later: warehouse, logistics, identity). The alternatives at project start:

1. **Microservices from day one** — many deployables, network calls everywhere, distributed transactions, heavy operational overhead.
2. **Classic monolith** — one deployable, no enforced boundaries; modules drift into a tangle as the project grows.
3. **Modular monolith** — one deployable, but modules with enforced boundaries and explicit APIs (Spring Modulith).

This is a solo-built portfolio project demonstrating production-grade architecture at grocery-fulfilment scale. Option 1's costs (network partitioning, saga complexity, deployment) have no business benefit at this scale; option 2 risks the exact spaghetti the project is meant to avoid.

## Decision

Build GrocerFlow as a **single deployable Spring Boot application** with **Spring Modulith** module boundaries: `identity`, `catalog`, `inventory`, `ordering`, `shared`. Modules expose **service interfaces** (APIs); internal packages are not accessible across module boundaries; Modulith's verification tests enforce this in CI.

## Consequences

- One process, one database, simple local transactions — the atomic stock-reservation requirement (Phase 0) stays a local DB problem.
- Module boundaries are test-enforced, so the "modular" claim is verifiable, not decorative.
- A module can later be extracted into its own service (Phase 4+ events/outbox make this a migration, not a rewrite) — without having paid microservice costs now.
- Cost: we must still *discipline* ourselves — Modulith enforces the API rule but does not design boundaries for us (see ADR-003).
