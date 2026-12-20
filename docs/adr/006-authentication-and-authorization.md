# ADR-006 — Authentication & Authorization

- **Status:** accepted
- **Date:** 2026-12-20

## Context

Through D12, GrocerFlow's vertical slice (`catalog → inventory → cart → order → atomic stock reservation`) had no authentication or authorization:

- Any caller could create/update/deactivate catalog items or mutate stock movements.
- `customerId` was accepted as an optional field in `CreateCartRequest` and `PlaceOrderRequest`, allowing arbitrary spoofing.
- Any caller could read or mutate another customer's cart or order, or replay another customer's `idempotency_key` to inspect their order.
- Numeric path/query IDs, SKU characters, and `unitPrice` decimal precision were not consistently validated against the PostgreSQL schema.

Phase 0 D13 introduces a minimal, production-shaped `identity` module with stateless authentication, RBAC, resource ownership checks, and hardened request validation while keeping Spring Modulith boundaries (ADR-003) intact.

## Decision

1. **Dedicated `identity` module (ADR-003):**
   - Owns the `users` table (`V2__create_identity.sql`: `id`, `email`, `username`, `password_hash`, `full_name`, `role IN ('CUSTOMER', 'ADMIN')`, `created_at`).
   - Exposes a minimal public API (`Role`, `AuthenticatedUser`, `CurrentUserProvider`). `identity` depends only on `shared`; `ordering` reads `AuthenticatedUser` via `@AuthenticationPrincipal`.
   - `User` does not extend `AuditableEntity` because `users` has no `updated_at` column (`ddl-auto=validate`).
2. **Stateless HS256 JWT via Spring Security 7 OAuth2 Resource Server:**
   - `POST /api/v1/auth/register` creates `CUSTOMER` accounts only (normalizes email/username to lowercase, hashes password with BCrypt, enforces 8–72 char limit matching BCrypt's 72-byte ceiling) and returns a Bearer JWT.
   - `POST /api/v1/auth/login` accepts email or username and verifies BCrypt; unknown users run a dummy BCrypt check and return the identical `401 Unauthorized` `ProblemDetail` (`Invalid credentials`) to prevent user enumeration.
   - `GET /api/v1/auth/me` returns the authenticated user profile (`password_hash` is never exposed).
   - Startup validation fails fast if `grocerflow.security.jwt.secret` is blank or shorter than 32 UTF-8 bytes; dev fallback secret logs a warning.
   - `JwtService` explicitly sets `JwsHeader.with(MacAlgorithm.HS256).build()` and includes `iss`, `sub` (user ID), `iat`, `exp`, `jti`, `username`, `email`, and `role`.
   - `JwtToAuthenticationConverter` maps JWT claims directly into an `AuthenticatedUser` principal and `ROLE_<role>` granted authority.
3. **RBAC access matrix (fail-closed `anyRequest().authenticated()`):**
   - **Public:** `GET /actuator/health/**`, `POST /api/v1/auth/register`, `POST /api/v1/auth/login`, `GET /api/v1/categories`, `GET /api/v1/products`, `GET /api/v1/products/*`, `GET /api/v1/inventory/*`.
   - **`ROLE_ADMIN` only:** `POST/PUT /api/v1/categories`, `POST/PUT/PATCH /api/v1/products/**`, `POST /api/v1/inventory`, `GET/POST /api/v1/inventory/*/movements`.
   - **`ROLE_CUSTOMER` or `ROLE_ADMIN`:** `/api/v1/carts/**`, `/api/v1/orders/**`.
   - Inventory movement/init matchers are declared before `GET /api/v1/inventory/*` so movement history stays admin-only.
4. **Principal-derived identity & IDOR prevention in `ordering`:**
   - `customerId` is removed from `PlaceOrderRequest` and `CreateCartRequest` is deleted; `carts.customer_id` and `orders.customer_id` come solely from `AuthenticatedUser.id()`.
   - Cart endpoints (`GET/POST/PUT/DELETE`) and checkout require cart ownership (`403 Forbidden` otherwise).
   - `GET /api/v1/orders/{orderId}` and `/history` require owner or `ADMIN` (`403` otherwise).
   - `GET /api/v1/orders` scopes results to `currentUser.id()` for customers (and rejects `?customerId=<other>` with `403`); `ADMIN` may list all or filter by `customerId`.
   - Idempotency key replay checks ownership: same customer receives `200 OK`; a different customer using an existing key receives `409 Conflict` with no order data leaked.
5. **Unified RFC 7807 `ProblemDetail` error & validation responses:**
   - `ProblemDetailSecurityHandlers` returns `application/problem+json` for filter-chain `401`/`403` using Boot 4's Jackson 3 `tools.jackson.databind.ObjectMapper`.
   - `GlobalExceptionHandler` maps `UnauthorizedException`/`AuthenticationException` (`401`), `ForbiddenException`/`AccessDeniedException` (`403`), and `HandlerMethodValidationException`/`ConstraintViolationException` (`400` with `fields`).
   - Added `@Positive` on numeric path/query/DTO IDs, `@Digits(integer = 8, fraction = 2)` on `unitPrice`, and `@Pattern` on `sku`.
6. **Frontend auth flow (Phase 0):**
   - `AuthContext` stores the JWT in `localStorage` (`grocerflow_auth_token`), hydrates via `GET /api/v1/auth/me`, and attaches `Authorization: Bearer <token>` on API requests.
   - Cart persistence keys are scoped per user (`grocerflow_cart_id_<userId>`) to prevent cross-account `403` conflicts.
   - `/login` supports Sign In / Create Account with a safe relative `?next=` redirect and a dev-profile demo customer helper.

## Alternatives considered

- **Session cookies with CSRF:** simpler revocation, but requires session store/CSRF plumbing for stateless API clients and future warehouse/driver mobile clients. Deferred as a possible BFF enhancement in Phase 1+.
- **External IdP (Keycloak / Auth0):** realistic for larger orgs, but heavy operational overhead for Phase 0's local vertical slice.
- **Accepting `customerId` from request body with validation:** rejected because trusting client-supplied identity breaks authorization boundaries.
- **RS256 asymmetric keys / JWKS:** unnecessary inside a single modular monolith where one service signs and verifies tokens.

## Consequences

- Every protected endpoint enforces authentication, RBAC, and ownership checks; unauthenticated, forbidden, and invalid requests return consistent `ProblemDetail` payloads.
- Dev-only demo accounts (`customer@grocerflow.local` / `Password123!`, `admin@grocerflow.local` / `AdminPass123!`) are seeded only under the `dev` profile (`R__dev_seed.sql`).
- Storing JWTs in `localStorage` is acceptable for Phase 0 local demo/portfolio scope, but exposes tokens to XSS if untrusted scripts run. Phase 1+ hardening path: `HttpOnly; Secure; SameSite=Lax` BFF cookies, short-lived access tokens with refresh token rotation/revocation, login rate limiting, and RS256/JWKS or an external IdP when splitting services.
