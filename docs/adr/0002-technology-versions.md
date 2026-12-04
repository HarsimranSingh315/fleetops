# ADR-0002: Technology versions for the API

- **Status:** Accepted
- **Date:** 2026-12-02
- **Deciders:** Founder (approver); Claude (author)
- **Requirements:** ADR-001, ADR-002 in the register; issues FND-03 (#7) and FND-04 (#8)

## Context

We need exact, supported versions so every contributor and CI build the same thing. Versions were
read from the projects' official release tags on GitHub on 2026-12-02, not guessed.

## Decision

| Component | Version | Why |
| --- | --- | --- |
| Java | 21 (LTS), Temurin in CI | Approved baseline. Java 25 LTS exists; moving to it is a later ADR |
| Spring Boot | 4.2.0 (starter parent) | Latest stable line; manages Spring Framework, Flyway, Testcontainers, PostgreSQL driver versions |
| Maven | 3.9.16 through Maven Wrapper 3.3.4 (`only-script`) | Nobody installs Maven; the wrapper downloads the pinned version |
| Flyway | 12.11.0 (managed by Boot 4.2.0) + `flyway-database-postgresql` | PostgreSQL support is a separate module since Flyway 10 |
| PostgreSQL JDBC driver | 42.7.14 (managed) | |
| Testcontainers | 2.0.5 (managed); modules `testcontainers-postgresql`, `testcontainers-junit-jupiter` | Real PostgreSQL in tests (ADR-015) |
| PostgreSQL server | 17 (`postgres:17-alpine` in tests and locally) | Offered by all three candidate hosts; revisit when the host is chosen (F-04) |
| REST Assured | 6.3.0 (not managed by Boot; pinned) | API tests |
| Node.js | 24 (LTS), pinned in `.nvmrc` | Supported until 2028 and already on the founder's Mac; Node 26 is newer, move with a later ADR |
| Next.js / React | 16.5.0 / 19.3.1 | Latest stable on npm (2026-12-03) |
| TypeScript | 5.9.3 | TypeScript 7 (the native rewrite) is out, but `eslint-config-next` 16.5 supports only `<6.1`; revisit when it does |
| ESLint | 9.39.5 | ESLint 10 exists, but Next.js's lint plugins (import, jsx-a11y, react) still declare ESLint ≤ 9 as their peer; Dependabot will flag the upgrade |
| Tailwind CSS | 4.3.5 (`@tailwindcss/postcss`) | |
| Playwright / axe-core | 1.65.2 / 4.14.1 | Browser tests on desktop and phone sizes, plus WCAG checks |

## Options considered

| Option | Why not chosen |
| --- | --- |
| Spring Boot 3.5.x | Older line with a shorter remaining support window |
| Gradle | Maven is already used in the founder's Java test projects and is simpler for one developer |
| PostgreSQL 18 | Newer, but not yet confirmed on every candidate host |

## Consequences

Dependabot proposes updates weekly. Spring Boot minor upgrades (4.3 …) are planned issues with their own
test run. Spring Boot 4 uses modular starters (`spring-boot-starter-webmvc`, `spring-boot-starter-flyway`)
and Jackson 3; examples written for Boot 3 may need adjusting.
