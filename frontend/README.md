# GrocerFlow — Customer Store (Frontend)

Next.js 16 (App Router) + TypeScript + Tailwind CSS storefront wired directly to the live GrocerFlow Spring Boot backend.

For starting PostgreSQL and the backend API, see the root [README.md](../README.md).

## Pages & Features

| Route | Purpose |
|-------|---------|
| `/` | Browse active products, filter by category, search by name/SKU, see live stock badges (`In Stock` / `Low Stock` / `Out of Stock`), and add items to cart (redirects guests to `/login`) |
| `/login` | Sign in (email or username) or register a new `CUSTOMER` account; includes a dev-profile demo customer helper |
| `/checkout` | Review order summary, view authenticated customer identity (derived from JWT principal), client-generated UUID `idempotencyKey`, submit order with double-submit protection, and handle `409 Conflict` stock errors **without clearing the cart** |
| `/orders` | List authenticated customer's orders sorted newest first (all orders for `ADMIN`) |
| `/orders/[orderId]` | Order confirmation banner, customer info, idempotency key, snapshotted item prices, and `PENDING → CONFIRMED` status history timeline |

Authentication stores the Bearer JWT in `localStorage` under `grocerflow_auth_token` (Phase 0 demo scope; see [ADR-006](../docs/adr/006-authentication-and-authorization.md)). Cart state is stored in PostgreSQL via `/api/v1/carts` and persisted per user under `grocerflow_cart_id_<userId>`.

## API Proxy & Configuration

All API requests go to same-origin `/api/v1/*` routes and are forwarded to the Spring Boot backend by `next.config.ts` `rewrites()`. This avoids CORS hacks during local development and forwards `Authorization` Bearer headers cleanly alongside D13 JWT auth.

By default the backend URL is `http://localhost:8080`. To override it, copy `.env.example` to `.env.local`:

```env
BACKEND_URL=http://localhost:8080
```

## Commands

```powershell
npm install     # install dependencies (first time)
npm run dev     # start dev server on http://localhost:3000
npm run lint    # run ESLint
npm run build   # run TypeScript check and production build
```
