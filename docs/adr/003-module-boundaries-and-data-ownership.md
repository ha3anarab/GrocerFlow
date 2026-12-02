# ADR-003 — Module boundaries & data ownership

- **Status:** accepted
- **Date:** 2026-11-29

## Context

In a modular monolith, modules inevitably need *each other's* data: `ordering` needs the product's price and active flag (catalog); `inventory` needs product ids (catalog); `ordering`/`carts` will reference users (identity). The naive solution — foreign keys and JPA relations across module tables — quietly destroys the boundaries: every module becomes coupled to another module's schema, and schema changes rip through the codebase.

## Decision

1. **Each module exclusively owns its tables** (ownership map in [ERD §2](../requirements/erd.md)).
2. **Foreign-key constraints exist only inside a module.** A column pointing into another module's tables (`stock.product_id`, `cart_items.product_id`, `order_items.product_id`, `carts.customer_id`) is a **plain column without a DDL foreign key**.
3. **Cross-module reads go through the referenced module's API** (e.g. `ordering` calls a `CatalogApi` to verify a product exists and is active before reserving stock) — never by querying another module's tables directly. Spring Modulith tests enforce rule 3.
4. **Cross-module consistency in Phase 0 = one local transaction.** From Phase 4, cross-module effects move to events + outbox (ADR-005).

## Consequences

- Modules can evolve their schemas independently; a catalog rename breaks no DDL elsewhere.
- **Referential integrity across modules is application-enforced** — it must be covered by integration tests (e.g. "order item always references an existing product"), not assumed from the DB.
- The plain-reference columns are documented in the ERD so reviewers can distinguish intentional cross-module references from missing constraints.
- When a module is later extracted to a service (Phase 4+), the API rule means the code barely changes — only the API transport does.
