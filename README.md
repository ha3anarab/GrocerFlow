# GrocerFlow

![CI](https://github.com/ha3anarab/GrocerFlow/actions/workflows/ci.yml/badge.svg)

End-to-End Grocery Fulfillment & Logistics Platform — customer store, catalog, inventory, ordering, and JWT auth, with **atomic stock reservation** as the core domain problem.

**Status: Phase 0 (Foundation) — Milestone 1 complete.**  
First runnable vertical slice: *browse catalog → sign in → build cart → place order → reserve stock atomically → confirmed order*. See [docs/plan/phase0-plan.md](docs/plan/phase0-plan.md).

## Stack

Java 21 · Spring Boot 4.2.0 · Spring Security 7 (OAuth2 Resource Server, HS256 JWT) · Spring Modulith 2.2.0 · PostgreSQL 17 + Flyway · Next.js 16 / TypeScript / Tailwind CSS v4 · Testcontainers · Docker Compose · GitHub Actions CI

## Architecture

GrocerFlow is a **single deployable modular monolith** ([ADR-001](docs/adr/001-modular-monolith.md)). Cross-module access happens exclusively through published service interfaces (`CatalogApi`, `InventoryApi`, `AuthenticatedUser` / `CurrentUserProvider`) and is verified by Spring Modulith (`ModularityTests`). There are **no cross-module DDL foreign keys** ([ADR-003](docs/adr/003-module-boundaries-and-data-ownership.md)).

```mermaid
flowchart LR
    UI["Next.js 16 Customer Store (localhost:3000)"] -->|"/api/v1 proxy"| API

    subgraph APP["Spring Boot 4.2 Modular Monolith (localhost:8080)"]
        API["REST Controllers + RFC 7807 ProblemDetail"]
        ID["identity (JWT + RBAC)"]
        CAT["catalog (CatalogApi)"]
        INV["inventory (InventoryApi)"]
        ORD["ordering (cart + order TX)"]
        SH["shared (AuditableEntity + errors)"]

        API --> ID
        API --> CAT
        API --> INV
        API --> ORD
        ORD --> CAT
        ORD --> INV
        INV --> CAT
        ID --> SH
        CAT --> SH
        INV --> SH
        ORD --> SH
    end

    ID --> DB[("PostgreSQL 17 + Flyway V1-V3 (127.0.0.1:5433)")]
    CAT --> DB
    INV --> DB
    ORD --> DB
```

### Module ownership

| Module | Owned tables | Published API / contract |
|---|---|---|
| `identity` | `users` | `Role`, `AuthenticatedUser`, `CurrentUserProvider` |
| `catalog` | `categories`, `products` | `CatalogApi`, `ProductSummary` |
| `inventory` | `stock`, `stock_movements`, `reservations` | `InventoryApi`, `ReservationLine`, `StockSummary` |
| `ordering` | `carts`, `cart_items`, `orders`, `order_items`, `order_status_history` | REST API only (Phase 0 leaf module) |
| `shared` | — | `AuditableEntity`, `GlobalExceptionHandler`, typed exceptions |

### Core domain invariant — Atomic stock reservation

Checkout runs in **one local PostgreSQL transaction** ([ADR-004](docs/adr/004-inventory-reservation-strategy.md)):

1. Locks the cart row (`PESSIMISTIC_WRITE`) and rechecks `idempotency_key` ownership.
2. Validates active products via `CatalogApi` and snapshots live prices into `order_items`.
3. Persists a `PENDING` order to claim its UUID and unique `idempotency_key`.
4. Calls `InventoryApi.reserveForOrder` in **ascending `productId` order** (prevents lock-order deadlocks) using an atomic conditional update:

   ```sql
   UPDATE stock
      SET quantity_on_hand = quantity_on_hand - :quantity,
          version = version + 1,
          updated_at = now()
    WHERE product_id = :productId
      AND quantity_on_hand >= :quantity
   ```

5. Records one negative `OUT` movement in the append-only `stock_movements` ledger (`quantity_on_hand = SUM(quantity_delta)`) and one `ACTIVE` row in `reservations`.
6. Transitions the order to `CONFIRMED` and clears the cart. Any failed line (missing, zero, or insufficient stock) rolls back the **entire** transaction and returns `409 Conflict` with the cart preserved.

## API quick reference

All error responses follow RFC 7807 `application/problem+json` (`ProblemDetail`).

| Access | Method & Path | Purpose |
|---|---|---|
| Public | `GET /actuator/health` | Service liveness/readiness healthcheck |
| Public | `POST /api/v1/auth/register` | Register a new `CUSTOMER` account and return a JWT |
| Public | `POST /api/v1/auth/login` | Sign in with email or username and return a JWT |
| Public | `GET /api/v1/categories` | List product categories |
| Public | `GET /api/v1/products`, `GET /api/v1/products/{id}` | Browse/inspect products (`?categoryId=&includeInactive=`) |
| Public | `GET /api/v1/inventory/{productId}` | Read current `quantityOnHand` and `version` |
| Authenticated | `GET /api/v1/auth/me` | Return current authenticated user profile |
| `CUSTOMER` / `ADMIN` | `POST /api/v1/carts`, `GET /api/v1/carts/{cartId}` | Create or read an owned cart |
| `CUSTOMER` / `ADMIN` | `POST/PUT/DELETE /api/v1/carts/{cartId}/items[/{productId}]` | Mutate cart items (`PESSIMISTIC_WRITE` locked) |
| `CUSTOMER` / `ADMIN` | `POST /api/v1/orders` | Idempotent checkout (`201` created, `200` replay, `409` conflict) |
| `CUSTOMER` / `ADMIN` | `GET /api/v1/orders`, `/{orderId}`, `/{orderId}/history` | Scoped to owner for `CUSTOMER`; filterable for `ADMIN` |
| `ADMIN` | `POST/PUT /api/v1/categories[/{id}]` | Create or update categories (case-insensitive unique) |
| `ADMIN` | `POST/PUT /api/v1/products[/{id}]` | Create or update products (`sku` is immutable after creation) |
| `ADMIN` | `PATCH /api/v1/products/{id}/activate\|deactivate` | Soft deactivate or reactivate a product |
| `ADMIN` | `POST /api/v1/inventory` | Initialize stock row (`INIT:<sku>` movement if qty > 0) |
| `ADMIN` | `POST/GET /api/v1/inventory/{productId}/movements` | Append manual movements (`IN`/`OUT`/`ADJUSTMENT`) & audit ledger |

## Repository structure

```text
├── .github/workflows/ci.yml   # GitHub Actions CI (backend tests + frontend lint/build)
├── docs/
│   ├── requirements/          # product requirements (D1), ERD (D2), decision record
│   ├── plan/                  # phase0-plan.md — D1–D14 plan + Milestone 1 checklist
│   └── adr/                   # architecture decision records (001–004, 006 + index)
├── frontend/                  # Next.js 16 + TypeScript + Tailwind CSS Customer Store
├── src/main/java/             # modular monolith: identity / catalog / inventory / ordering / shared
├── src/main/resources/        # config, Flyway migrations (V1–V3) & dev seed (R__dev_seed.sql)
├── src/test/java/             # unit, Modulith, schema, API, security, concurrency & E2E tests
├── pom.xml                    # Maven build
├── mvnw / mvnw.cmd            # Maven wrapper (no global Maven needed)
└── docker-compose.yml         # Dev-only PostgreSQL 17 + backend containers (loopback-bound)
```

## Documentation

| Doc | What it answers |
|---|---|
| [Product requirements](docs/requirements/product-requirements.md) | what we build, roles, workflows, failure scenarios, MVP scope |
| [ERD / database design](docs/requirements/erd.md) | entities, constraints, index strategy, invariants |
| [Decision record](docs/requirements/decision-record.md) | stack + architecture decisions and deliberately deferred scope |
| [Phase 0 plan](docs/plan/phase0-plan.md) | day-by-day build plan and Milestone 1 definition of done |
| [ADRs](docs/adr/README.md) | modular monolith · PostgreSQL · module boundaries · inventory reservation · auth & authorization |
| [Frontend guide](frontend/README.md) | Customer Store pages, API proxy configuration, and frontend commands |

## Getting started (full stack locally)

### Prerequisites

- **JDK 21**
- **Docker Desktop** (for PostgreSQL and Testcontainers tests)
- **Node.js 22+** and **npm**

> **Development-only defaults:** `docker-compose.yml` binds ports to loopback (`127.0.0.1:5433` and `127.0.0.1:8080`). Default database credentials and the fallback `GROCERFLOW_JWT_SECRET` are strictly for local development and must be overridden in non-local environments.

### Option 1 — Fast local dev (recommended)

1. **Start PostgreSQL** (exposed on `127.0.0.1:5433` to avoid conflicting with a local PostgreSQL on `5432`):

   ```powershell
   docker compose up -d postgres
   ```

2. **Start the Spring Boot backend** with the `dev` profile (applies Flyway `V1`–`V3` and idempotent `R__dev_seed.sql` with 4 grocery products and 2 demo accounts):

   - Customer: `customer@grocerflow.local` / `Password123!` (`CUSTOMER`)
   - Admin: `admin@grocerflow.local` / `AdminPass123!` (`ADMIN`)

   ```powershell
   # Windows (PowerShell)
   .\mvnw.cmd spring-boot:run "-Dspring-boot.run.profiles=dev"

   # macOS / Linux
   ./mvnw spring-boot:run -Dspring-boot.run.profiles=dev
   ```

   Healthcheck: `http://localhost:8080/actuator/health`

3. **Start the Next.js Customer Store** in a separate terminal:

   ```powershell
   cd frontend
   npm install   # first time only
   npm run dev
   ```

   Open `http://localhost:3000`. All browser requests to `/api/v1/*` are proxied same-origin by `frontend/next.config.ts` to `BACKEND_URL` (default: `http://localhost:8080`).

### Option 2 — PostgreSQL + backend via Docker Compose

```powershell
docker compose up -d --build
```

Then start the frontend in a separate terminal (`cd frontend && npm install && npm run dev`).

### Stopping & resetting the database

```powershell
docker compose down      # stop containers, keep database volume
docker compose down -v   # stop containers and wipe volume (re-seeds on next dev start)
```

## Quick API smoke flow (dev profile)

With PostgreSQL and the backend running on `http://localhost:8080` (`dev` profile):

```bash
# 1. Healthcheck & seeded catalog
curl -s http://localhost:8080/actuator/health
curl -s http://localhost:8080/api/v1/products

# 2. Sign in as seeded customer and capture JWT
TOKEN=$(curl -s -X POST http://localhost:8080/api/v1/auth/login \
  -H "Content-Type: application/json" \
  -d '{"identifier":"customer@grocerflow.local","password":"Password123!"}' | jq -r '.accessToken')

# 3. Create a cart and add product 1 (qty 2)
CART_ID=$(curl -s -X POST http://localhost:8080/api/v1/carts \
  -H "Authorization: Bearer $TOKEN" | jq -r '.id')

curl -s -X POST "http://localhost:8080/api/v1/carts/$CART_ID/items" \
  -H "Authorization: Bearer $TOKEN" \
  -H "Content-Type: application/json" \
  -d '{"productId":1,"quantity":2}'

# 4. Place an idempotent order (returns 201 CONFIRMED)
IDEM_KEY=$(uuidgen | tr '[:upper:]' '[:lower:]')
curl -s -X POST http://localhost:8080/api/v1/orders \
  -H "Authorization: Bearer $TOKEN" \
  -H "Content-Type: application/json" \
  -d "{\"cartId\":\"$CART_ID\",\"idempotencyKey\":\"$IDEM_KEY\"}"

# 5. Confirm stock decremented (50 -> 48)
curl -s http://localhost:8080/api/v1/inventory/1
```

## Running tests & quality checks

### Backend (requires Docker running for Testcontainers)

```powershell
.\mvnw.cmd test   # Windows
./mvnw test       # macOS / Linux
```

### Frontend

```powershell
cd frontend
npm run lint
npm run build
```

### What is verified

| Suite | Covers |
|---|---|
| `ModularityTests` | Spring Modulith boundary verification (no illegal cross-module access) |
| `FlywaySchemaMigrationTests` | `V1`–`V3` schema, CHECK/UNIQUE constraints, case-insensitive category index, no seed leakage |
| `CatalogAndInventoryApiTests` | Category/product lifecycle, SKU immutability, concurrent category case conflict, movement ledger invariant I2 |
| `OrderingApiTests` | Cart lifecycle (locked concurrent increments), price snapshots, idempotent replay, order total cap (`NUMERIC(12,2)`) |
| `StockReservationTests` | Partial multi-line rollback, uninitialized stock `409`, retry after restock, post-reservation DB trigger rollback (PRD F3) |
| `StockConcurrencyTests` | 2-way & 10-way last-unit races, scarce stock, sufficient-stock hot SKU, multi-item overlap, mixed checkout + restock |
| `InventoryReservationServiceTests` | Input validation, optimistic `version` bump lost-update proof, deterministic `productId ASC` lock-ordering proof |
| `SecurityAndValidationApiTests` | Register/login/`/me`, no user enumeration, RBAC, IDOR prevention across carts/orders/keys, `ProblemDetail` validation |
| `JwtServiceTests` | HS256 token issuance, claims, expiration, tampered-token rejection |
| `OrderStateMachineTests` | Legal/illegal order status transitions and total precision cap |
| `ReservationTests` | Domain state transitions and invariants for `Reservation` |
| `Phase0VerticalSliceE2eTests` | Full cross-module journey (admin setup → browse → register → cart → price change → checkout → replay → restock recovery) |
| Frontend `lint` & `build` | ESLint rules, TypeScript type checking, Next.js 16 production build |

## Roadmap & deliberately deferred scope

Phase 0 intentionally keeps architecture minimal and defers infrastructure until domain requirements justify it ([decision record](docs/requirements/decision-record.md) §3):

- **Phase 1 — Core Commerce:** Order cancellation & reservation release (`RELEASE` movement), order modification, full customer store, BFF/HttpOnly cookie auth hardening.
- **Phase 2 — Warehouse:** Picking/packing workflows, multi-location stock, RabbitMQ workers with retry/DLQ.
- **Phase 3 — Logistics:** Delivery slots, drivers, routes, WebSocket live tracking.
- **Phase 4 — Distributed:** Transactional outbox, Kafka event publishing (`ADR-005`), saga orchestration, idempotent consumers.
- **Phase 5 — Performance & Production:** Redis caching, k6 load testing, query profiling, OpenTelemetry/Prometheus/Grafana, Kubernetes + AWS.
- **Phase 6 — Portfolio & Interview:** Final polish, demo walkthrough, architecture review notes.
