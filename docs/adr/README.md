# Architecture Decision Records (ADRs)

Decisions in GrocerFlow are recorded as short ADRs so that **every technical choice is explainable and defendable** (engineering standard from the [decision record](../requirements/decision-record.md)).

## Format

Each ADR: `NNN-short-title.md` with **Status** (proposed / accepted / deprecated) · **Date** · **Context** · **Decision** · **Consequences**. Once *accepted*, an ADR is only changed by writing a new ADR that supersedes it.

## Index

| ADR | Title | Status | Date |
|-----|-------|--------|------|
| [001](001-modular-monolith.md) | Modular Monolith (Spring Modulith) | accepted | 2026-11-29 |
| [002](002-postgresql-primary-database.md) | PostgreSQL as primary database | accepted | 2026-11-29 |
| [003](003-module-boundaries-and-data-ownership.md) | Module boundaries & data ownership | accepted | 2026-11-29 |
| [004](004-inventory-reservation-strategy.md) | Inventory reservation strategy (conditional update vs optimistic locking) | accepted | 2026-12-20 |
| 005 | Event publishing (outbox pattern) | planned — Phase 4 | — |
| [006](006-authentication-and-authorization.md) | Authentication & authorization | accepted | 2026-12-20 |
| [007](007-order-lifecycle-cancellation-and-delta-modification.md) | Order lifecycle, cancellation & delta modification | accepted | 2026-12-29 |
| [008](008-refresh-token-rotation-and-cookie-hardening.md) | Refresh token rotation & HttpOnly cookie hardening | proposed | 2026-12-25 |
