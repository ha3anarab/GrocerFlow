# ADR-008 — Refresh Token Rotation & HttpOnly Cookie Hardening

- **Status:** proposed
- **Date:** 2026-12-25
- **Supersedes (token storage/lifetime parts of):** [ADR-006](006-authentication-and-authorization.md)

## Context

In Phase 0 (`ADR-006`), GrocerFlow issued HS256 JWT access tokens stored in browser `localStorage`. That kept D13 minimal, but left two documented production gaps:
1. **XSS token theft:** any injected script can read `localStorage` and exfiltrate the bearer token.
2. **No revocation or short rotation window:** compromised tokens stay valid until expiration with no server-side kill switch for logout or detected theft.

## Decision

1. **Split-token model (short-lived access token + rotating refresh cookie):**
   - **Access token:** HS256 JWT with **15-minute** TTL, returned in JSON body and held **only in frontend memory** (React state/context). Never written to `localStorage` or `sessionStorage`.
   - **Refresh token:** cryptographically random opaque token (256-bit entropy) with **7-day** TTL, delivered solely via `Set-Cookie` with `HttpOnly; SameSite=Lax; Path=/api/v1/auth` (`Secure` configurable via property, `false` only for local HTTP `dev`).
2. **Persistent hashed storage (`V5__create_refresh_tokens.sql`, `identity` module):**
   - Store only the **SHA-256 hex hash** (`token_hash`, `UNIQUE`) — never plaintext tokens.
   - Track `family_id UUID` per login session, `expires_at`, `revoked_at`, and `replaced_by_id` (self-FK).
3. **Rotation & reuse detection:**
   - `POST /api/v1/auth/refresh` locks the token row (`PESSIMISTIC_WRITE`), checks expiration and revocation, rotates to a new token in the same `family_id`, marks the old token `revoked_at = now()` with `replaced_by_id`, and returns a fresh access token + cookie.
   - **Reuse detection:** if a refresh token with `revoked_at IS NOT NULL` is presented again, assume compromise and **revoke every token in the same `family_id`**, clear the cookie, and return `401 Unauthorized`.
4. **Explicit logout endpoints:**
   - `POST /api/v1/auth/logout` revokes the current token family and clears the cookie (`204 No Content`).
   - `POST /api/v1/auth/logout-all` (authenticated) revokes all active refresh tokens for `currentUser.id()` and clears the cookie (`204 No Content`).
5. **CSRF posture:**
   - Access-token-authenticated API calls use `Authorization: Bearer <token>` (immune to ambient cookie CSRF).
   - Refresh/logout cookie endpoints are scoped to `Path=/api/v1/auth`, use `SameSite=Lax`, and are called same-origin via the Next.js `/api/v1` proxy.

## Alternatives considered

- **Keep `localStorage` JWT:** unacceptable for a senior portfolio showcase after Phase 0; leaves XSS exposure open.
- **Server-side Redis sessions:** Redis is deliberately deferred until Phase 5; PostgreSQL handles refresh-token volume comfortably at Phase 1 scale.
- **RS256 + JWKS / External IdP (Keycloak):** unnecessary operational weight inside a single modular monolith; revisit if services split post-Phase 4.

## Consequences

- Eliminates persistent bearer tokens in `localStorage` and enables immediate session revocation and theft detection.
- Adds one lightweight DB table (`refresh_tokens`) and one DB lookup on refresh (once per 15 minutes per active user), keeping normal API requests stateless.
- Frontend `AuthContext` performs silent refresh on app hydration and transparent single-retry refresh on `401` responses.
