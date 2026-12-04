# Security

## Reporting a problem

This is a private repository. If you find a security problem (a leaked secret, a way to see another
company's data, a vulnerable dependency), **do not open a public issue or post it in a chat.** Tell
the founder directly (Harsimran Singh, via GitHub `@HarsimranSingh315` or the private contact you were
given) with what you found and how to reproduce it. If a secret was exposed, revoke it first, then report.

## Secrets

- No secret ever goes into Git, an issue, a pull request, a chat or an AI prompt.
- Local secrets live in `.env` (ignored by Git). `.env.example` lists variable names with fake values.
- CI secrets live in GitHub Actions secrets, scoped per environment.
- Cloud secrets live in the hosting provider's secret store.
- Exposed credentials are revoked immediately, then rotated, then reported.
- CI scans the full Git history for secrets on every push and pull request.

## Data

- Development and CI use synthetic data only.
- Real carrier data is allowed only after the written design-partner agreement (SRS COM-01 to COM-04),
  and only in staging or production, never on a laptop outside the application.
- Discovery samples in `docs/discovery/` must be redacted (names, addresses, rates, phone numbers,
  licence and ID numbers removed) and shared with written permission.

## Accounts

- Two-factor authentication is required on every GitHub account with access.
- Personal access tokens are fine-grained, minimum scope, with an expiry date. Never paste a token
  anywhere except the prompt that asks for it.

## Security scans in CI (SEC-09)

Every push and pull request runs three scans. A red scan blocks the merge.

| Scan | Tool | Fails CI when |
| --- | --- | --- |
| Secrets, full Git history | gitleaks | Any secret is found |
| Dependencies (every Java library Maven resolves, npm `package-lock.json`) | OSV-Scanner | A HIGH or CRITICAL vulnerability (CVSS 7.0+) is found |
| Our own code (Java, TypeScript/React, Python) | Semgrep CE | A rule of severity ERROR matches |

Lower-severity findings are printed in the job log and kept as a download on the run page; read them
when you touch that area. Each scanner first scans a deliberately bad file (`scripts/testdata/`) and
CI fails if it finds nothing, so a broken scanner can't pass silently.

GitHub's own code scanning (CodeQL) needs a paid plan for private repositories, so we use Semgrep CE
(free, open source) instead. Semgrep's registry rules are used only inside our CI, which their licence
allows.

**If a scan flags something:** fix it (usually by upgrading the dependency). If it truly can't be fixed
yet, record an accepted risk in the same pull request, with the reason and a review date, and get the
founder's approval:

- Dependency: add an entry to `osv-scanner.toml` at the repository root (pass it to the scan with
  `--config`): `[[IgnoredVulns]]` with `id`, `ignoreUntil` (at most 90 days ahead) and `reason`.
- Code: put `// nosemgrep: <rule-id> -- <reason>` on the flagged line.

## Application security

The product's security requirements (tenant isolation, authentication, audit, malware scanning,
privacy) are in `docs/requirements/srs-v2.4.md` and change requests CR-13 and CR-14.
