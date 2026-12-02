# Contributing

Read [`AGENTS.md`](AGENTS.md) first. This file covers the mechanics of making a change.

## Workflow: trunk-based

`main` is always releasable. Work happens on short branches (1–3 days) that merge through pull requests.

1. Pick or create a GitHub issue. It must list requirement IDs, acceptance criteria and dependencies.
2. Create a branch from the latest `main`:
   ```
   git switch main
   ```
   ```
   git pull --rebase origin main
   ```
   ```
   git switch -c feat/12-tenant-context
   ```
3. Make the smallest complete change. Add or update tests named after requirement IDs.
4. Commit with a Conventional Commit message (below). Each commit should build.
5. Push and open a pull request with the template filled in, including real test output or a CI link.
6. The founder reviews and **squash-merges**. AI agents never merge their own pull requests.
7. Delete the branch after merge.

## Branch names

| Type | Pattern | Example |
| --- | --- | --- |
| Feature | `feat/<issue>-<name>` | `feat/12-tenant-context` |
| Bug fix | `fix/<issue>-<name>` | `fix/31-dst-gap` |
| Chore / tooling | `chore/<issue>-<name>` | `chore/4-ci-security` |
| Docs | `docs/<issue>-<name>` | `docs/7-runbook-restore` |

## Commit messages (Conventional Commits)

```
<type>(<scope>): <what changed> (#<issue>, <REQ-ID>)
```

Examples: `feat(dispatch): block overlapping bookings (#12, DSP-04)` ·
`chore(ci): add secret scanning (#4, SEC-09)`. Types: `feat`, `fix`, `chore`, `docs`, `test`,
`refactor`, `build`, `ci`.

## Pull requests

- One issue per pull request. Keep it reviewable (aim for under ~400 changed lines excluding generated files).
- Fill in every section of the template. "Tested" means real output or a CI link, never a claim.
- If you touched a migration, say so and describe how it was tested.
- UI changes include a screenshot.

## Conflicts

Rebase your branch on `main` (`git pull --rebase origin main`), resolve locally, rerun the tests.
Never resolve a conflict by deleting someone else's change; ask instead.

## Two agents or people at once

Each works on its own branch. Two agents on one Mac use separate `git worktree` folders. Push before
switching machines or tools: work that is not pushed is invisible to everyone else.

## Database migrations

- Flyway files: `V<yyyyMMddHHmm>__<what>.sql` (timestamps avoid clashes between branches).
- Never edit a migration that has been merged. Add a new one.
- Destructive changes happen in two steps: expand (add new, keep old) in one release, contract
  (remove old) in a later one. This keeps rollback of the application safe.

## Releases

Semantic version tags on `main` (`v0.1.0`, `v0.2.0` …). Release notes come from merged pull requests,
and `CHANGELOG.md` is updated. Hotfixes use a `fix/` branch and a patch tag.

## Dependencies

Dependabot opens weekly pull requests. Security fixes are reviewed within 7 days. Major upgrades
(Java, Spring Boot, Next.js) are planned issues with their own tests and an ADR note.

## Traceability

Every requirement worked on has a row in `docs/requirements/traceability.csv`. Run
`python3 scripts/check_traceability.py` before pushing; CI runs it too.
