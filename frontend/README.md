# GrocerFlow — Customer Store (Frontend)

Next.js 16 (App Router) + TypeScript + Tailwind CSS storefront wired directly to the live GrocerFlow Spring Boot backend.

For starting PostgreSQL and the backend API, see the root [README.md](../README.md).

## Pages & Features

| Route | Purpose |
|-------|---------|
| `/` | Browse active products, filter by category, search by name/SKU, see live stock badges (`In Stock` / `Low Stock` / `Out of Stock`), and add items to cart |
| `/checkout` | Review order summary, enter optional `Customer ID`, view client-generated UUID `idempotencyKey`, submit order with double-submit protection, and handle `409 Conflict` stock errors **without clearing the cart** |
| `/orders` | List persisted orders sorted newest first |
| `/orders/[orderId]` | Order confirmation banner, customer info, idempotency key, snapshotted item prices, and `PENDING → CONFIRMED` status history timeline |

Cart state is stored in PostgreSQL via `/api/v1/carts` and persisted across page reloads using the `grocerflow_cart_id` key in `localStorage`.

## API Proxy & Configuration

All API requests go to same-origin `/api/v1/*` routes and are forwarded to the Spring Boot backend by `next.config.ts` `rewrites()`. This avoids CORS hacks during local development and prepares for cookie/auth integration in D13.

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
