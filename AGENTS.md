# AGENTS.md — rules for every contributor (human or AI)

This file is the canonical rule book for FleetOps (working name). Every coding agent (Claude Code,
Claude in the cloud, or any other tool) and every human contributor follows it. If another document
disagrees with this file, this file wins until it is changed through a pull request.

**Founding principle:** think like a software company, build like an enterprise engineering team, and
release like a startup: small, reliable increments validated by real customers.

FleetOps is a commercial, multi-tenant transportation management system (TMS) for Canada–US trucking
carriers. It is not a demo or a portfolio project. Real companies will run their business on it.

## 1. Where things are

| You need | Look in |
| --- | --- |
| What the product must do | `docs/requirements/srs-v2.4.md` (frozen baseline) |
| Changes to the baseline | `docs/requirements/planning-pack-g0-v0.1.md` (change-request register CR-12 onward) |
| Requirement → issue → test mapping | `docs/requirements/traceability.csv` |
| Technical decisions | `docs/adr/` (index in `docs/adr/README.md`) |
| How we work (environments, CI/CD, Git) | `CONTRIBUTING.md`, `docs/engineering/engineering-plan.md` |
| Current state and next tasks | `PROJECT_STATUS.md` |
| The backlog | GitHub Issues on `HarsimranSingh315/fleetops` |

Never copy content between these files. Link to the canonical one.

## 2. Session start — do these before changing anything

1. Read this file and `PROJECT_STATUS.md`.
2. Run `git status`, `git branch --show-current` and `git log --oneline -15`.
3. If there are uncommitted changes you did not make: **stop and ask the founder.** Never stash, reset,
   overwrite or delete them.
4. Open the assigned GitHub issue. Read its requirement IDs in the SRS and any linked ADR.
5. Read the existing code and tests in the area before editing.
6. Write the scope (in / out) in the issue or pull request before coding. If the task is unclear or
   conflicts with the SRS, ask instead of guessing.

## 3. Session end — leave the repo ready for the next person

1. Run the relevant checks (`make check` once it exists, otherwise the commands in the issue) and
   record the **real** results, including failures. Never report a test as passing that you did not run.
2. Commit on your branch with a Conventional Commit message naming the issue and requirement IDs.
3. Push the branch and open or update a pull request using the template.
4. Update `PROJECT_STATUS.md`: what is done, what is not, known problems, the next recommended task.
5. Leave no stray files, debug code or failing build behind.

## 4. Never (applies to everyone, no exceptions without written founder approval)

- Never overwrite, discard or "clean up" another contributor's uncommitted or unpushed work.
- Never run `git reset --hard`, `git clean -fd`, `git push --force`, `git branch -D` or delete a remote
  branch without explicit approval in the conversation or issue.
- Never commit to `main` directly. Every change goes through a pull request. (The repo is on the free
  GitHub plan, so `main` is not technically protected: this rule is enforced by discipline.)
- Never merge your own pull request if you are an AI agent. The founder merges.
- Never commit secrets, tokens, `.env` files, real customer data or real personal data.
- Never paste secrets, production logs or customer documents into any AI tool.
- Never change modules unrelated to the assigned issue, even to "improve" them. Open an issue instead.
- Never add a dependency, service or paid resource without stating why in the pull request; anything
  large or paid needs an ADR and founder approval.
- Never edit `docs/requirements/srs-v2.4.md`. Changes go into the change-request register.
- Never invent test results, customer facts, competitor facts, completed work or deployment status.

## 5. Engineering standards (summary — details in the SRS and ADRs)

- **Architecture:** one Spring Boot modular monolith (`services/api`) and one Next.js app (`apps/web`).
  No microservices, Kafka, Kubernetes or Redis without a measured need and an ADR.
- **Modules:** `platform`, `shared`, then business modules added when their release starts
  (`dispatch`, `execution`, `support`, `documents`, `billing`, `settlements`). Each has `api/`,
  `application/`, `domain/`, `infrastructure/`. Modules call each other only through `application`
  services or events; never through another module's repositories or tables.
- **Tenancy:** every tenant-owned table has `organization_id`, row-level security enabled and forced,
  and composite foreign keys. The tenant comes from the signed-in membership, never from the request.
  Another tenant's record returns 404.
- **Money:** `NUMERIC` with an explicit currency; never floating point. One currency per invoice,
  payment and settlement.
- **Time:** stored in UTC (`timestamptz`); shown in the facility's IANA time zone.
- **Critical commands** follow the idempotency contract (planning pack, CR-14).
- **State:** each object has its own state machine with a transition table (CR-15).
- **Migrations:** Flyway, `V<yyyyMMddHHmm>__<what>.sql`; never edit a merged migration.
- **Tests:** named `<RequirementID>_<behaviour>` (e.g. `SEC02_queryWithoutTenantReturnsNoRows`);
  integration tests use real PostgreSQL through Testcontainers.
- **Errors:** RFC 9457 problem details with a correlation ID; no stack traces or internals in responses.
- **Logs:** structured; no secrets, tokens or unnecessary personal data.

## 6. Definition of done

A task is done only when, where applicable: the acceptance criteria in the issue are met; tests exist
and pass in CI; tenant isolation and authorization are tested; errors are handled; accessibility
basics are checked for UI; migrations are tested; docs and `traceability.csv` are updated; no secrets
are exposed; nothing unrelated broke; the evidence (CI link) is in the pull request; and the founder
has approved it.

## 7. Roles

| Who | Does |
| --- | --- |
| Founder (Harsimran Singh) | Product owner and engineering approver; merges pull requests; approves spend and releases |
| Claude Code / Claude (cloud) | Implementation on its own branch, one agent per branch |
| Gemini, Kimi, ChatGPT | Review documents and pull request diffs; they do not push code |
| Carrier staff | Business validation and acceptance testing |

## 8. Gates that still apply

Infrastructure and platform work (releases B1–B5 / v0.1) may proceed. **Business features (v0.2
onward) may be built and tested with synthetic data only** (CR-26, approved 4 Dec 2026).

- **Any real company or driver data** waits for written authorization from the design partner covering
  data handling, integration access, confidentiality, intellectual property and pilot responsibilities
  (COM-01 to COM-04).
- **Samsara (or any provider) integration code** waits for verified API access (INT-01) and an approved
  integration contract (ADR-017, INT-02). Core modules never depend on a provider's data model.
- **Cross-border fields** wait for validation (XB-01). FleetOps is never described as a certified
  customs filing system.
- **The pilot** waits for the fallback plan (CR-22).

See `PROJECT_STATUS.md` for the current state of each gate.
