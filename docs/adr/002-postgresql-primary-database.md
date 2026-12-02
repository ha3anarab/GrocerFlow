# ADR-002 — PostgreSQL as primary database

- **Status:** accepted
- **Date:** 2026-11-29

## Context

The core of a grocery fulfilment platform is **relational truth**: inventory levels, order state, money. The candidates:

1. **PostgreSQL** — full ACID, row-level locking, rich constraint language, partial indexes, JSONB, strong tooling/Flyway support.
2. **MySQL** — valid relational alternative; weaker constraint expressiveness (no partial indexes, weaker CHECK support in older versions).
3. **MongoDB** — document model; multi-document transactions exist but are not a fit for "stock level must equal the sum of movements" style invariants.

## Decision

Use **PostgreSQL** as the single primary datastore, managed exclusively through **Flyway** migrations (no JPA `ddl-auto=update`).

## Consequences

- Row-level locking + `CHECK` constraints directly support the atomic stock reservation (ADR-004, D9) and the never-negative invariant (ERD I1).
- `gen_random_uuid()` (built-in, PG 13+) gives us UUID keys without an extension.
- JSONB is available if a later phase needs document-shaped payloads (e.g. delivery metadata) without a second database.
- A single database keeps Phase 0/1/2 transactions local; the cost is accepted explicitly because the domain is transactional by nature.
