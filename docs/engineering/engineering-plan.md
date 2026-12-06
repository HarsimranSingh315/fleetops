# FleetOps (working name) — Engineering environment and collaboration plan

Approved by the founder on 2 Dec 2026 (E-01). Decisions taken: **E-02** free GitHub plan for now (no branch protection on private repos, so the rules in AGENTS.md are enforced by discipline and review); **E-03** repository on the founder's personal account (`HarsimranSingh315/fleetops`), can move to an organization later; **E-04** both Claude in the cloud workspace and Claude Code on the founder's Mac work on this repo, each on its own branch.

This is the original plan as approved. Where it differs from the files in the repository root (README, AGENTS.md, CONTRIBUTING.md), the root files win.

## Assessment

The model is right: the repository is the single source of truth, and humans and AI tools follow the same rules. Six points need changing before we start. After you approve, this plan becomes files in the repository (README, AGENTS.md, CONTRIBUTING.md, docs/engineering/) and this doc is retired. It's the last planning document.

| # | Assumption | My view |
| --- | --- | --- |
| 1 | "Inspect my actual Mac first" | This session runs in the cloud and isn't linked to your Mac, so I can't see it. You run the check commands in the local environment section and paste the output, or Claude Code on your Mac does the check itself. |
| 2 | "Claude remembers across sessions" | I don't remember code or decisions between conversations. Memory notes only hold facts about you. Continuity comes from repository files, issues and commit history, which is why the session rituals below are mandatory. |
| 3 | Ten collaboration documents | Too many to keep in sync. Merge them to seven, with one home per fact: handover notes go into PROJECT\_STATUS.md and pull requests; the changelog starts at the first release; CLAUDE.md just points to AGENTS.md. |
| 4 | A protected main branch on a private repo | GitHub Free doesn't offer branch protection on private repositories; it needs GitHub Pro or higher (see Sources). Decision E-02: pay for Pro (about $4 USD a month), or rely on discipline until a second contributor joins. |
| 5 | Staging from day one | Not needed until there's something to show the carrier, around the end of v0.1. Until then everything runs locally and in CI, at $0. |
| 6 | Five AI tools contributing code | Only one coding agent writes code on a branch. Gemini, Kimi and ChatGPT review documents and pull requests; they don't push. Otherwise implementations conflict. |

There's also one practical limit in this cloud workspace: it can't download Java libraries from Maven Central. So Java builds and tests I write here are verified in GitHub Actions, and I read those results before reporting anything as passing.

## How we keep working across sessions

Every session, yours or any AI's, starts by reading the same few files and ends by updating them. Nobody, including me, needs to remember anything.

### The seven files, one job each

| File | Holds | Updated when |
| --- | --- | --- |
| `README.md` | What the product is; how to install, run and test it | Setup changes |
| `AGENTS.md` | Canonical rules for every AI tool and human: session rituals, coding standards, forbidden actions, definition of done | Rules change |
| `CLAUDE.md` | One line, `@AGENTS.md`, plus Claude-only tips; Claude Code reads it automatically each session | Rarely |
| `CONTRIBUTING.md` | Branches, commits, pull requests, migrations, reviews | Workflow changes |
| `SECURITY.md` | How to report a problem; secrets rules; data rules | Rarely |
| `PROJECT_STATUS.md` | Current release, what's done, in progress, blocked, next 3 tasks; a short handover section for unfinished work | End of every session that changed something |
| `CHANGELOG.md` | User-visible changes per release | Each release, from v0.1.0 |

Detail lives elsewhere and is linked, never copied: requirements in `docs/requirements/` (SRS export, change requests, `traceability.csv`), decisions in `docs/adr/`, procedures in `docs/runbooks/`, and the backlog in **GitHub Issues**.

### Session start (every contributor)

1. Read `AGENTS.md` and `PROJECT_STATUS.md`.
2. Run `git status`, `git branch --show-current` and `git log --oneline -15`.
3. If there are uncommitted changes you didn't make, stop and ask. Never stash, reset or overwrite them.
4. Open the assigned issue; read its requirement IDs in the SRS and any linked ADR.
5. Read the existing code and tests in the area before changing anything.
6. Write down the scope (what's in, what's out) in the issue or pull request before coding.

### Session end

1. Run the relevant checks (`make check` locally, or CI) and record the **real** results, including failures.
2. Commit with a clear message that names the issue and requirement IDs; push the branch; open or update the pull request.
3. Update `PROJECT_STATUS.md`: done, not done, known problems, next recommended task.
4. Leave the repository clean: no stray files, no failing build on `main`.

### How you and I continue on the same project

- **You on your Mac:** work on a branch, push, open a pull request.
- **Claude Code on your Mac:** starts in the repo folder, reads `CLAUDE.md` → `AGENTS.md`, sees your branch and changes, and continues from there.
- **Claude in this cloud workspace:** clones the GitHub repo, works on its own branch, pushes and opens a pull request. It can't see work that isn't pushed, so push before switching.
- **Reviewers (Gemini, Kimi, ChatGPT):** get the pull request diff or a doc to read; they comment, they don't commit.
- **The rule that ties it together:** if something matters, it's written in the repo or an issue. A decision made only in a chat isn't a decision yet.

## Repository structure

The repo starts with only the folders v0.1 uses. Each later folder is added by the issue that first needs it, so there are no empty placeholders.

```text
fleetops/
├── apps/web/                 NOW    Next.js app: office workspaces; driver PWA added in v0.3
├── services/api/             NOW    Spring Boot modular monolith (Maven)
│   └── src/main/java/ca/fleetops/
│       ├── platform/         NOW    organizations, memberships, auth, audit
│       ├── shared/           NOW    money, time, idempotency, errors, tenant context
│       ├── dispatch/         v0.2   orders, loads, stops, assignments
│       ├── execution/        v0.3   driver events, problems, border references
│       ├── support/          v0.3   cases, contact log
│       ├── documents/        v0.4   upload, scanning, completeness
│       ├── billing/          v0.5   charges, invoices, factoring, receivables
│       └── settlements/      v0.6   pay rules, statements
├── packages/api-client/      v0.2   TypeScript client generated from OpenAPI
├── quality/
│   ├── e2e/                  NOW    Playwright smoke tests
│   ├── data-generator/       NOW    synthetic tenants and records
│   └── performance/          v0.2   k6
├── infrastructure/
│   ├── local/                NOW    compose.yaml: PostgreSQL, Mailpit; ClamAV + MinIO in v0.4
│   └── deploy/               end of v0.1  staging configuration for the chosen host
├── docs/
│   ├── requirements/         NOW    SRS export, change requests, traceability.csv
│   ├── adr/                  NOW    ADR-001 …
│   ├── engineering/          NOW    local setup details, environments, release process
│   ├── runbooks/             NOW    restore drill, incident, fallback (filled as needed)
│   └── discovery/            NOW    redacted discovery notes only
├── scripts/                  NOW    db-reset.sh, check-prereqs.sh
├── .github/                  NOW    workflows/, PR and issue templates, CODEOWNERS, dependabot.yml
├── Makefile                  NOW    one entry point: make up, make dev, make test …
├── .env.example              NOW    every variable, no real values
└── README.md, AGENTS.md, CLAUDE.md, CONTRIBUTING.md, SECURITY.md, PROJECT_STATUS.md
```

No separate UI component package yet: shared components live in `apps/web/src/components/` until a second front end exists.

### Module rules (backend)

- Each business module (`dispatch`, `billing` …) has `api/` (controllers, request and response types), `application/` (use cases, transactions), `domain/` (entities, rules, state machines) and `infrastructure/` (repositories, external adapters).
- Modules talk to each other only through another module's `application` services or published events, never by reaching into its repositories or tables.
- `shared/` holds technical building blocks only, never business rules.
- These rules are checked by an ArchUnit test, so CI fails if one module imports another's internals.
- Database tables are prefixed per module (`dsp_load`, `bil_invoice`) so ownership is visible.

### Naming

| Thing | Convention | Example |
| --- | --- | --- |
| Java package | `ca.fleetops.<module>.<layer>` | `ca.fleetops.dispatch.domain` |
| Flyway migration | `V<yyyyMMddHHmm>__<what>.sql` (timestamps avoid clashes between branches) | `V202701051430__create_organizations.sql` |
| Test | `<RequirementID>_<behaviour>` | `SEC02_queryWithoutTenantReturnsNoRows` |
| Branch | `<type>/<issue>-<short-name>` | `feat/12-tenant-context` |
| API path | `/api/v1/<plural-resource>` | `/api/v1/loads` |
| React component | PascalCase file | `DispatchBoard.tsx` |

The package root `ca.fleetops` changes when the product gets its real name (D-01). It's a one-time rename.

## Local environment and Mac setup

Docker runs only the services (PostgreSQL and a fake mail server). The API and web app run directly on the Mac for fast reloads and easy debugging. One `Makefile` holds every command, so nobody has to remember long ones.

### How it fits together

| Piece | Runs as | Port | Notes |
| --- | --- | --- | --- |
| PostgreSQL (same major version as hosting) | Docker | 5432 | Data in a named volume; two roles like production (owner for migrations, app for runtime) |
| Mailpit | Docker | 8025 (web) | Catches every email locally; nothing is really sent |
| API (Spring Boot) | `./mvnw spring-boot:run` | 8080 | Flyway migrates on start in dev; health at `/actuator/health`; hot reload with DevTools |
| Web (Next.js) | `npm run dev` | 3000 | Talks to the API through its server-side layer |
| ClamAV, MinIO | Docker | — | Added in v0.4 with documents |

The Maven wrapper (`./mvnw`) ships in the repo, so Maven doesn't need installing. Node is pinned in `.nvmrc`.

### Everyday commands

| Command | Does |
| --- | --- |
| `make doctor` | Checks that every tool and version is installed; prints what's missing |
| `make up` / `make down` | Start or stop PostgreSQL and Mailpit |
| `make api` / `make web` | Run the API or the web app with hot reload |
| `make seed` | Load synthetic companies, users and (later) loads |
| `make test` | Unit and integration tests (Testcontainers starts its own database) |
| `make check` | Everything CI runs: format, lint, tests, migrations, security scans |
| `make db-reset` | Wipe and recreate the **local** database; refuses unless it points at localhost and you type "reset" |
| `make logs` | Follow the Docker service logs |

Settings come from `.env` (copied from `.env.example`, never committed). Each environment has its own Spring profile: `dev`, `test`, `staging`, `prod`.

### Step 1: check what your Mac already has

Run these one at a time and paste me the output:

```
sw_vers
```

```
uname -m
```

```
brew --version
```

```
git --version
```

```
java -version
```

```
node -v
```

```
docker --version
```

```
gh --version
```

```
claude --version
```

`uname -m` shows `arm64` for Apple Silicon or `x86_64` for Intel. Everything below works on both.

### Step 2: install only what's missing

Apple's command-line tools:

```
xcode-select --install
```

Homebrew (if `brew` wasn't found), from [brew.sh](https://brew.sh):

```
/bin/bash -c "$(curl -fsSL https://raw.githubusercontent.com/Homebrew/install/HEAD/install.sh)"
```

Git and the GitHub CLI:

```
brew install git gh
```

Java 21:

```
brew install --cask temurin@21
```

A Node version manager (it reads the repo's `.nvmrc`):

```
brew install fnm
```

Docker: install **Docker Desktop** from docker.com (choose Apple Silicon or Intel to match `uname -m`).

Claude Code ([official instructions](https://code.claude.com/docs/en/overview)):

```
curl -fsSL https://claude.ai/install.sh | bash
```

An editor: IntelliJ IDEA for Java (the separate Community cask was discontinued), VS Code for the web app (or VS Code for both):

```
brew install --cask intellij-idea visual-studio-code
```

### Step 3: connect to GitHub

```
gh auth login
```

```
git config --global user.name "Harsimran Singh"
```

For your commit email, use your GitHub **noreply** address (GitHub → Settings → Emails) so your personal email stays out of the history:

```
git config --global user.email "<your-id>+<username>@users.noreply.github.com"
```

Once the repo exists, `git clone`, then `make doctor` confirms the setup.

## Git and GitHub workflow

We use trunk-based development: `main` is always releasable, and work happens on short branches (1–3 days) merged through pull requests. GitFlow's long-lived develop and release branches add merge work that a one- or two-person team doesn't need.

| Topic | Rule |
| --- | --- |
| Branches | `feat/<issue>-<name>`, `fix/<issue>-<name>`, `chore/…`, `docs/…`; one issue per branch; delete after merge |
| Commits | Conventional Commits: `feat(dispatch): block overlapping bookings (#12, DSP-04)`; small, each one builds |
| Pull requests | Template asks for: issue, requirement IDs, what changed, how it was tested (real output), risks, migration notes, screenshots for UI |
| Merging | Squash merge after CI is green and the founder approves; AI agents never merge their own pull request |
| `main` protection | Required checks, no direct pushes, no force-push (needs GitHub Pro on a private repo: decision E-02) |
| Releases | Semantic version tags `v0.1.0`, `v0.2.0` … on `main`; release notes from merged pull requests; `CHANGELOG.md` updated |
| Hotfix | `fix/` branch from `main`, same checks, patch tag `v0.2.1` |
| Conflicts | Rebase your branch on `main` (`git pull --rebase origin main`), resolve locally, rerun tests; never resolve by deleting someone else's change |
| Parallel work | Each contributor or agent on its own branch; for two agents on one Mac, use separate `git worktree` folders |
| Migrations | Timestamped filenames; one migration per pull request where possible; never edit a merged migration, add a new one; destructive changes in two steps (expand, then contract in a later release) |
| Dependencies | Dependabot weekly; security updates reviewed within 7 days; major upgrades as their own pull request with tests |
| Backlog | GitHub Issues with labels (`release:v0.1`, `type:feature`, `req:SEC-02`), an issue template asking for requirement IDs, acceptance criteria and dependencies; a GitHub Project board for status |

**Never, for anyone (written into AGENTS.md):** overwrite or discard another person's uncommitted work; run `git reset --hard`, `git clean`, `git push --force` or branch deletion without explicit approval; commit secrets or real customer data; change unrelated modules; merge or deploy without the required approval.

## Environments, hosting and costs

The three environments share the same code and container image, but each has its own database, storage, secrets and accounts. Only development exists now. Staging comes at the end of v0.1, and production only after the pilot gates.

|  | Development | Staging | Production |
| --- | --- | --- | --- |
| Where | Your Mac (and CI) | Managed cloud host, Canadian region | Same host, separate project/account |
| Data | Synthetic only | Synthetic, or authorized and protected test data | Real customer data, after the agreement and gates |
| Deploys | On every save | Automatically after merge to `main` | Manual approval of a tagged release |
| Database | Docker PostgreSQL | Managed PostgreSQL, daily backups | Managed PostgreSQL, point-in-time recovery |
| Access | You | You + invited testers | Customers; admin access audited |
| Starts | Now | End of v0.1 (FND-21) | After the pilot gates (SRS release plan) |

### Hosting options to compare (at FND-21, before any spend)

All three have Canadian regions. Prices change, so the comparison uses current price pages and a written quote for our size. Nothing is bought without your approval.

| Option | App | Database | Canadian region | Fit |
| --- | --- | --- | --- | --- |
| DigitalOcean | App Platform (containers) | Managed PostgreSQL | Toronto | Simplest to run; low fixed cost |
| Microsoft Azure | Container Apps or App Service | Azure Database for PostgreSQL (Flexible Server) | Canada Central, Canada East | Familiar from your plans; more settings to manage; startup credits possible |
| Amazon Web Services | ECS on Fargate (ECS Express Mode); App Runner closed to new customers on 30 April 2026 | RDS PostgreSQL | Montreal, Calgary | Most options; most complexity |

What we compare: monthly cost at pilot size, backups and point-in-time recovery, deployment effort, data residency, logs and monitoring, and how hard it is to move away later. Containers keep the move possible.

The priced comparison for staging (FND-21 Step 1, 5 Dec 2026) is in [hosting-comparison.md](hosting-comparison.md).

### Cost estimate (planning ranges, not quotes)

| Item | Now | From staging | From production |
| --- | --- | --- | --- |
| GitHub | Free, or Pro for branch protection (about $4 USD a month, check current price) | Same | Team plan when a second engineer joins |
| GitHub Actions | Free monthly minutes on private repos; we watch usage | Same | Same |
| Hosting + database + storage | $0 | about $30–80 CAD a month | about $60–150 CAD a month |
| Identity service | $0 (local) | Free tier likely | Depends on vendor (F-03) |
| Domain + email | — | about $20–40 CAD a year | Same |
| Not included | Legal review, insurance, security testing, AI subscriptions |  |  |

## CI/CD pipeline

Every pull request runs the checks below in GitHub Actions, and all of them must pass before merge. After a merge, the same commit is built once into a versioned container image that later moves to staging and production unchanged.

### On every pull request

| Job | Checks | From |
| --- | --- | --- |
| backend | Compile, format check (Spotless), unit tests, ArchUnit module rules | v0.1 |
| backend-integration | Testcontainers PostgreSQL: migrations from empty, RLS and tenant tests (SEC-06), idempotency tests, REST Assured API tests | v0.1 |
| frontend | Type check, ESLint, Prettier check, unit tests, production build | v0.1 |
| contract | OpenAPI spec generated and compared with the committed one; the TypeScript client still compiles | v0.2 |
| e2e-smoke | Start API + web + database; Playwright smoke and accessibility checks | v0.1 |
| security | Dependency scan, secret scan on full history, static analysis (CodeQL or similar) | v0.1 |
| traceability | Every requirement in the current release has an issue and a test ID (`traceability.csv`) | v0.1 |
| migration-safety | New migration files only (merged ones unchanged); apply on a copy of the last staging backup | staging onward |

### After merge to `main` (from staging onward)

1. Build the API and web container images once, tagged with the commit SHA; record a software bill of materials.
2. Deploy to staging; run database migrations first, as the owner role.
3. Run automated smoke tests against staging; post the result on the commit.
4. For a release, tag `v0.x.y`; release notes are drafted from the merged pull requests.
5. Production deploy needs your manual approval in GitHub (environment protection), then runs the same image, then post-deploy checks.

### Rollback

- **Application:** redeploy the previous image tag (one command, documented in a runbook).
- **Database:** a new image doesn't undo a migration. Migrations are written to be backward compatible (expand first, contract in a later release), so the previous image still works. A real data problem is fixed by a forward migration, or, in the worst case, by point-in-time restore following the restore-drill runbook.

Every image, deployment and test report links back to its commit SHA.

## Versions and dependencies

Run supported long-term versions, pin exact versions in the repo, and upgrade on purpose. Exact numbers are chosen at bootstrap from each project's official release page and recorded in ADR-002. I won't guess them here.

| Tool | Policy | Pinned in |
| --- | --- | --- |
| Java | 21 LTS (approved baseline). Java 25 is also an LTS release; moving to it is a later ADR, not a silent swap | `pom.xml`, CI, `.sdkmanrc` |
| Spring Boot | Latest stable release line at bootstrap that supports Java 21; patch updates monthly | `pom.xml` (parent) |
| Maven | Through the Maven wrapper | `.mvn/wrapper` |
| Node.js | Current Active LTS at bootstrap | `.nvmrc`, `package.json` engines |
| Package manager | npm (lock file committed) | `package-lock.json` |
| Next.js / React / TypeScript | Latest stable at bootstrap | `package.json` |
| PostgreSQL | The newest major version the chosen host offers; the same major locally and in Testcontainers | `compose.yaml`, test config |
| Flyway, Testcontainers, REST Assured, Playwright | Managed by the Spring Boot dependency set where possible; otherwise pinned | `pom.xml`, `package.json` |
| Docker images | Pinned by version tag; base images updated monthly | `compose.yaml`, Dockerfiles |

**Update rhythm:** Dependabot opens weekly pull requests; security fixes are merged within 7 days; minor versions monthly; major versions (Spring Boot, Next.js, Java) only as a planned issue with its own tests and ADR note. No dependency is added without a reason in the pull request. Anything large or unusual gets an ADR.

## Security and secrets

No secret ever lives in the repository, a chat or an AI prompt. Each environment has its own secrets, stored where that environment runs.

| Area | Rule |
| --- | --- |
| Local secrets | `.env` on your Mac only (ignored by Git); `.env.example` lists names with fake values |
| CI secrets | GitHub Actions secrets, scoped per environment (staging, production) |
| Cloud secrets | The host's secret store; injected as environment variables at runtime |
| Rotation | Database and API credentials rotated at least yearly and immediately if exposed; runbook in `docs/runbooks/` |
| Leak prevention | Secret scanning in CI on full history; a pre-commit hook (gitleaks) recommended locally; logs redact tokens and personal data |
| Database access | Separate roles: owner (migrations only), app (runtime, RLS enforced), read-only (reports); no shared superuser use |
| GitHub account | Two-factor authentication on, now; fine-grained tokens with the minimum scope and an expiry date |
| AI tools | Synthetic data only; never paste `.env`, production logs or customer documents into any AI chat; agents can't reach production credentials |
| Production access | Only through the deploy pipeline; manual console access is logged and rare |
| Dependencies | Scanned in CI; critical findings block merge |
| Customer data | Never on your laptop outside the app; exports encrypted and deleted after use |

Application security requirements (tenant isolation, sign-in abuse, audit) are already in SRS v2.4 and change requests CR-13 and CR-14. This section covers only the engineering environment.

## Bootstrap phases and backlog

Bootstrap runs in five phases, each ending with something you can run or check yourself. Phases B1 to B3 are engineering infrastructure only, with no business features and no customer data, so they can start before G0. Business features (v0.2) still wait for the G0 conditions.

| Phase | Delivers | Issues | Needs from you | Done when |
| --- | --- | --- | --- | --- |
| **B0** Set-up | Repo created, 2FA on, Mac checked | — | Create repo; paste Mac check output; decisions E-01 to E-04 | I can push to the repo; your tools listed |
| **B1** Repo foundation | README, AGENTS, CLAUDE, CONTRIBUTING, SECURITY, PROJECT\_STATUS; issue and PR templates; labels; Dependabot; security CI; traceability file | FND-01, FND-02, FND-06, FND-23 | Review the pull request | CI green; you've read AGENTS.md and agree with it |
| **B2** Running skeleton | Spring Boot API with health check, Next.js shell with navigation, PostgreSQL + Mailpit in Docker, Flyway baseline, Makefile, `.env.example`, build CI | FND-03, FND-04, FND-05, FND-24 | Run it on your Mac | Fresh clone → `make up`, `make api`, `make web` → browser shows "API up, database up"; CI green |
| **B3** Data and tenant foundation | Database roles, organizations, RLS, tenant context, cross-tenant tests, idempotency, audit, tenant lifecycle, synthetic data | FND-07 to FND-11, FND-14, FND-16, FND-20 | Review each pull request | All tenant and idempotency tests pass in CI |
| **B4** Identity and admin | Sign-in, MFA, invitations, roles, abuse protection, design system, admin screens | FND-12, FND-13, FND-15, FND-17, FND-18, FND-19 | Identity vendor (F-03) | Invite → sign in → role change works end to end |
| **B5** Staging | Hosted staging, backups, monitoring, restore drill, v0.1 release | FND-21, FND-22 | Hosting choice and spend approval (F-04) | Tagged `v0.1.0`; restore drill report saved |

The FND-01 to FND-22 issues with their acceptance tests are in the planning pack. This plan adds two:

| ID | Issue | Depends on | Acceptance test |
| --- | --- | --- | --- |
| FND-23 | GitHub Project board, labels, issue and PR templates; create all FND issues from the planning pack | FND-01 | Every FND issue exists with requirement IDs, acceptance criteria and dependencies |
| FND-24 | Makefile, `scripts/check-prereqs.sh` (`make doctor`), safe `make db-reset`, `.env.example` | FND-03, FND-05 | On a clean Mac, `make doctor` names each missing tool; `db-reset` refuses a non-local database |

After each pull request I report: what changed, the files touched, the real CI results (with a link), what's left, and the next task. `PROJECT_STATUS.md` gets the same update.

## Decisions for you

Four decisions are needed before B1. Two more (identity and hosting) can wait until B4 and B5.

| ID | Decision | Options | Recommendation | Needed by |
| --- | --- | --- | --- | --- |
| E-01 | Approve this plan: seven repo files, structure, trunk-based workflow, CI design | Approve / change | Approve; it then becomes repo files and this doc is retired | B1 |
| E-02 | Branch protection on the private repo | GitHub Pro (about $4 USD a month) now / free plan with discipline until a second contributor | Pro now: it stops accidental pushes to `main`, including by AI agents | B1 |
| E-03 | Who owns the repo | Your personal account / a free GitHub organization for the company | An organization: the company owns the code, and adding people later is easier (private-repo branch protection on an organization needs the Team plan, so if cost matters, start personal and transfer later) | B0 |
| E-04 | Where Claude works | This cloud workspace pushing to GitHub / Claude Code on your Mac / both | Both: cloud now (no setup needed), Claude Code on your Mac once installed; the repo rules make them interchangeable | B1 |
| F-03 | Identity service vendor | Managed OIDC / built with Spring Security | Managed, after a price and data-residency check | B4 |
| F-04 | Hosting provider | DigitalOcean / Azure / AWS (Canadian regions) | Decide from the priced comparison ([hosting-comparison.md](hosting-comparison.md), FND-21 Step 1) | B5 |

**Next step:** reply with your choices for E-01 to E-04, create the repository, and paste the Mac check output. I start B1 as soon as I can reach the repo.

### Sources

- [About protected branches — GitHub Docs](https://docs.github.com/en/repositories/configuring-branches-and-merges-in-your-repository/managing-protected-branches/about-protected-branches) (protected branches on private repositories need GitHub Pro, Team or Enterprise)
- [Claude Code overview — install methods, CLAUDE.md and AGENTS.md](https://code.claude.com/docs/en/overview)
