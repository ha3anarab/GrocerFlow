# GrocerFlow

End-to-End Grocery Fulfillment & Logistics Platform — customer store, catalog, inventory and ordering, with **atomic stock reservation** as the core domain problem.

**Status: Phase 0 (Foundation) in progress** — first vertical slice: *product → cart → order → atomic stock reservation → confirmed order*. See [docs/plan/phase0-plan.md](docs/plan/phase0-plan.md).

## Stack

Java 21 · Spring Boot 4.2.0 · PostgreSQL 17 + Flyway · Next.js 16 / TypeScript / Tailwind CSS · Modular Monolith (Spring Modulith 2.2.0) · Docker Compose

## Repository structure

```text
├── docs/
│   ├── requirements/          # product requirements (D1), ERD (D2), decision record
│   ├── plan/                  # phase0-plan.md — D1–D14 day-by-day plan + milestones
│   └── adr/                   # architecture decision records (001–004, 006 + index)
├── frontend/                  # Next.js 16 + TypeScript + Tailwind CSS Customer Store
├── src/main/java/             # backend (modular monolith: identity / catalog / inventory / ordering / shared)
├── src/main/resources/        # config, Flyway migrations (db/migration/) & dev seed (db/seed/)
├── src/test/java/             # unit + Testcontainers integration & concurrency tests
├── pom.xml                    # Maven build
├── mvnw / mvnw.cmd            # Maven wrapper (no global Maven needed)
└── docker-compose.yml         # PostgreSQL 17 + backend container setup
```

## Documentation

| Doc | What it answers |
|-----|-----------------|
| [Product requirements](docs/requirements/product-requirements.md) | what we build, who it's for, failure scenarios, MVP scope |
| [ERD / database design](docs/requirements/erd.md) | entities, constraints, index strategy, invariants |
| [Decision record](docs/requirements/decision-record.md) | stack + architecture decisions and what is deliberately deferred |
| [Phase 0 plan](docs/plan/phase0-plan.md) | day-by-day build plan, milestone 1 definition of done |
| [ADRs](docs/adr/README.md) | modular monolith · PostgreSQL · module boundaries · inventory reservation · auth & authorization |
| [Frontend guide](frontend/README.md) | Customer Store pages, API proxy configuration, and frontend commands |

## Getting started (full stack locally)

### Prerequisites

- **JDK 21**
- **Docker Desktop** (for PostgreSQL and Testcontainers tests)
- **Node.js 22+** and **npm**

### Option 1 — Fast local dev (recommended)

1. **Start PostgreSQL** (exposed on host port `5433` by default to avoid conflicting with a local PostgreSQL on `5432`):

   ```powershell
   docker compose up -d postgres
   ```

2. **Start the Spring Boot backend** with the `dev` profile (applies Flyway `V1`+`V2` schemas and idempotent `R__dev_seed.sql` with 4 sample grocery products and 2 demo accounts):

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

Then start the frontend in a separate terminal:

```powershell
cd frontend
npm install   # first time only
npm run dev
```

### Stopping & resetting the database

```powershell
docker compose down      # stop containers, keep database volume
docker compose down -v   # stop containers and wipe volume (re-seeds on next dev start)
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
