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

## Application security

The product's security requirements (tenant isolation, authentication, audit, malware scanning,
privacy) are in `docs/requirements/srs-v2.4.md` and change requests CR-13 and CR-14.
