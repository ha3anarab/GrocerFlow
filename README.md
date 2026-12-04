# GrocerFlow

End-to-End Grocery Fulfillment & Logistics Platform — customer store, catalog, inventory and ordering, with **atomic stock reservation** as the core domain problem.

**Status: Phase 0 (Foundation) in progress** — first vertical slice: *product → cart → order → atomic stock reservation → confirmed order*. See [docs/plan/phase0-plan.md](docs/plan/phase0-plan.md).

## Stack

Java 21 · Spring Boot · PostgreSQL + Flyway · Next.js/TypeScript · Modular Monolith (Spring Modulith) · Docker Compose

## Repository structure

```
├── docs/
│   ├── requirements/          # product requirements (D1), ERD (D2), decision record
│   ├── plan/                  # phase0-plan.md — D1–D14 day-by-day plan + milestones
│   └── adr/                   # architecture decision records (001–003 + index)
├── src/main/java/             # backend (modular monolith: catalog / inventory / ordering / shared)
├── src/main/resources/        # config, Flyway migrations (db/migration/)
├── src/test/java/             # unit + integration tests
├── pom.xml                    # Maven build
└── mvnw / mvnw.cmd            # Maven wrapper (no global Maven needed)
```

## Documentation

| Doc | What it answers |
|-----|-----------------|
| [Product requirements](docs/requirements/product-requirements.md) | what we build, who it's for, failure scenarios, MVP scope |
| [ERD / database design](docs/requirements/erd.md) | entities, constraints, index strategy, invariants |
| [Decision record](docs/requirements/decision-record.md) | stack + architecture decisions and what is deliberately deferred |
| [Phase 0 plan](docs/plan/phase0-plan.md) | day-by-day build plan, milestone 1 definition of done |
| [ADRs](docs/adr/README.md) | why modular monolith · why PostgreSQL · how modules own their data |

## Getting started

### Run with Docker Compose (PostgreSQL + backend)

```bash
docker compose up -d --build
```

- Backend healthcheck: `http://localhost:8080/actuator/health`
- PostgreSQL is exposed on host port `5433` by default (override via `POSTGRES_PORT`) to avoid conflicting with a local PostgreSQL on `5432`.
- Stop the stack: `docker compose down`

### Run tests (requires Docker running for Testcontainers)

```bash
./mvnw test        # macOS / Linux
.\mvnw.cmd test    # Windows
```
