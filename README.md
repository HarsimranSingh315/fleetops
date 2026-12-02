# FleetOps (working name)

A transportation management system (TMS) for small and medium Canada–US trucking carriers: dispatch,
driver operations, customer support, documents, invoicing, factoring and driver settlements in one
multi-tenant cloud product.

> **Status:** engineering foundation (bootstrap phase B1). No product features yet. See
> [`PROJECT_STATUS.md`](PROJECT_STATUS.md) for what is done and what is next.

## Start here

| If you are… | Read |
| --- | --- |
| Any contributor, human or AI | [`AGENTS.md`](AGENTS.md) — the rules, session rituals and definition of done |
| Making a change | [`CONTRIBUTING.md`](CONTRIBUTING.md) — branches, commits, pull requests, migrations |
| Looking for requirements | [`docs/requirements/`](docs/requirements/) — SRS v2.4, change requests, traceability |
| Looking for technical decisions | [`docs/adr/`](docs/adr/) |
| Reporting a security problem | [`SECURITY.md`](SECURITY.md) |

## Repository layout

```text
docs/requirements/   SRS v2.4 (frozen), change-request register and G0/v0.1 plan, traceability.csv
docs/adr/            architecture decision records
docs/engineering/    approved engineering environment and collaboration plan
docs/discovery/      redacted customer-discovery notes only
scripts/             repository checks and developer scripts
.github/             CI workflows, issue and pull request templates, Dependabot
```

The backend (`services/api`), web app (`apps/web`), local infrastructure (`infrastructure/local`) and
`Makefile` arrive in bootstrap phase B2.

## Running it

Nothing to run yet. From phase B2 the commands will be:

```
make doctor
make up
make api
make web
```

## Checks you can run now

```
python3 scripts/check_traceability.py
```

## Technology baseline

Java 21 · Spring Boot (modular monolith) · PostgreSQL + Flyway · Next.js + React + TypeScript ·
Tailwind · Docker Compose (local) · GitHub Actions · JUnit, Mockito, Testcontainers, REST Assured,
Playwright. See `docs/adr/README.md`.

## Ownership

Private and proprietary. © 2026 Harsimran Singh. All rights reserved. No licence is granted to use,
copy or distribute this code.
