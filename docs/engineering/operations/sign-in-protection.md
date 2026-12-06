# Sign-in protection, security headers and reserved slugs (operator procedure)

FND-17 (#21): SEC-10, SEC-13, SEC-14. Scope and founder clarifications are on issue #21 (5 Dec 2026).

## Who protects what

| Threat | Protected by |
| --- | --- |
| Guessing a person's password, per-account lockout | **Auth0** (passwords are typed on Auth0's page, never on FleetOps): Brute-force Protection and Suspicious IP Throttling |
| Floods of sign-in starts or made-up sign-in callbacks | FleetOps website rate limits (below) |
| Guessing invitation tokens; using invitation login setup to create Auth0 logins | FleetOps website rate limits (below) |
| Privileged sessions lasting too long | ID-2: absolute 12-hour limit for owner, admin, accounting and manager sessions |
| Injected or framed pages | Content Security Policy and security headers on every answer |

**Founder check (each Auth0 tenant):** under Security → Attack Protection, confirm that **Brute-force
Protection** and **Suspicious IP Throttling** are on (identity plan, step 5). CI can't test Auth0
itself.

## The limits

| Entry point | Per client address | Per invitation |
| --- | --- | --- |
| Start sign-in (`/auth/login`) | 20 per 15 minutes | — |
| Sign-in callback (`/auth/callback`) | 20 per 15 minutes | — |
| Open or accept an invitation | 10 per 15 minutes | — |
| Invitation login setup | 10 per 15 minutes | 3 per hour |

Over a limit, the person gets **429 Too Many Requests** with `Retry-After` and a page saying "Too
many attempts. Try again in N minutes." The block lifts by itself when the window ends. Login setup
is checked **before** the API (and Auth0) is called.

**A carrier is locked out:** they wait for the time shown (at most 15 minutes, or an hour for one
invitation's login setup). If an office shares one internet address and many people sign in at once,
20 sign-ins per 15 minutes can be reached. Tell them to wait the time shown, and record it as a known
issue so the limit can be reviewed with real numbers. There is no unlock button.

## Where the client address comes from (the trust boundary)

The website always runs through `apps/web/server.mjs` (`npm run dev`, `npm start`). For every request
it removes any address headers the caller sent and sets its own:

- **`FLEETOPS_TRUSTED_PROXIES=0`** (default, local development and CI): the connection's own address.
  `X-Forwarded-For` is ignored, because without a proxy in front it was written by the caller.
- **`FLEETOPS_TRUSTED_PROXIES=N`** (deployed): the address the outermost of the `N` trusted proxies saw
  (the `N`th entry from the right of `X-Forwarded-For`). Set `N` to the real number of proxies. **Never
  set it higher:** a too-high number lets callers choose their own address again.

A request that didn't pass through `server.mjs` (for example if someone ran `next start` directly)
lands in one shared bucket, which is strict rather than open, and the website logs a warning.

**Staging and production requirements** (checklist on FND-21, #25; founder review of PR #78):
- **The web origin** is reachable **only through the trusted proxy**. A direct connection to the
  website is refused, because a correct hop count only helps if every request comes through that
  chain.
- **The API** is reachable **only privately**, from the website, never from the internet. The
  website's limits protect only traffic that goes through the website.
- **The edge sanitizes forwarded address headers:** it sets or appends `X-Forwarded-For` with the
  address it saw, and drops any `x-fleetops-*` headers the caller sent.
- `FLEETOPS_TRUSTED_PROXIES` matches the real proxy chain (F-04).
- **The limiter is tested through the deployed path:** from outside, forged `X-Forwarded-For` values
  all land in one bucket, and the 21st sign-in start in 15 minutes gets 429. CI proves only the local
  zero-proxy case.

## What is stored, and when it is deleted

Counters live in `web_session.rate_limit`. Only the website role can use the table. An address or
invitation is stored only as an **HMAC** with a key derived from the website's session key, so the table
holds no IP addresses. Addresses never go into logs or the audit log.

**When it is deleted:** every rate-limit check first deletes the rows whose window has ended, and the
website's periodic session cleanup does the same. A keyed address hash is therefore deleted **at the
next rate-limit check by anyone after its window ends**. If nobody visits, it stays until the next
check or cleanup.

## Test-only settings

| Setting | Used by | Meaning |
| --- | --- | --- |
| `FLEETOPS_TEST_RATE_LIMIT_MULTIPLIER` | CI's main browser suite | Multiplies every limit (that suite signs in many times from one address) |
| `FLEETOPS_TEST_RATE_LIMIT_WINDOW_SECONDS` | CI's rate-limit step | Short windows, so "a fresh window" doesn't take 15 minutes |

The website **refuses to start** with either setting when `FLEETOPS_ENVIRONMENT` is `staging` or
`production`. The limits themselves are proven in CI's rate-limit step, with the real thresholds:
10,000 made-up sign-in callbacks get no session; a real sign-in over the limit is refused and works in a
fresh window; and login setup stops before Auth0.

## Security headers and Content Security Policy

**Website, every answer** (pages, redirects, 404, 429, static files):
- `X-Content-Type-Options: nosniff`, `X-Frame-Options: DENY`.
- `Referrer-Policy: strict-origin-when-cross-origin` (invitation pages: `same-origin`).
- A `Permissions-Policy` with no camera, microphone, location, payment or USB.
- `Cross-Origin-Opener-Policy: same-origin`.
- `Strict-Transport-Security` over HTTPS only.

**Pages and redirects also get a strict Content Security Policy:**
- Scripts run only if they carry that answer's one-time **nonce** (`'strict-dynamic'`); never
  `unsafe-inline`, and `unsafe-eval` only in local development.
- `object-src 'none'`, `base-uri 'none'`, `frame-ancestors 'none'`.
- Forms may post only to FleetOps, and sign-out may continue to the identity provider.

**API, every answer** (errors included): the same basic headers, plus:
- `Content-Security-Policy: default-src 'none'; frame-ancestors 'none'; base-uri 'none'; form-action 'none'`;
- `Referrer-Policy: no-referrer`;
- `Cross-Origin-Resource-Policy: same-origin`;
- `Cache-Control` with `no-store`.

## Reserved organization slugs

The database refuses these as an organization's slug:
- **SRS:** `api`, `www`, `app`, `mail`, `admin`;
- **founder additions:** `auth`, `login`, `status`, `support`, `help`, `docs`, `security`, `billing`,
  `fleetops`.

**Before migrating a database that already has organizations:** PostgreSQL checks existing rows when
the constraint is added (migration `V202612061300`), so the migration fails if one already uses a
reserved slug. Run this first, and rename any organization it finds, with the founder:

```
SELECT id, slug FROM fleetops.organization
WHERE slug IN ('api','www','app','mail','admin','auth','login','status','support','help','docs','security','billing','fleetops');
```

Provisioning such a slug fails with "violates check constraint `organization_slug_not_reserved`".
Nothing is created, and the failure is recorded. Slugs that only *contain* one of these words (for
example `admin-freight`) are fine.
