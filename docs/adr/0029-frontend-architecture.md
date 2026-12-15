# ADR-0029: Production frontend architecture for the Private Beta

- **Status:** **Proposed** (15 Dec 2026). Not approved. Nothing built. Production screens wait for UX-01 to pass
  (two real carrier employees, each finishing at least four of five tasks without help).
- **Issue:** #104, #94. Details: [frontend-workspace-implementation.md](../engineering/frontend-workspace-implementation.md).
- **Builds on:** ADR-014 (the browser never calls the API), ADR-0018 (web sessions), the security headers
  (strict CSP with a nonce).

## Context

The API for the Action Required workspace and Load 360 exists on `main` (G-1, #153, G-5 to G-7). The web app today
is server-rendered with form posts to same-origin route handlers. The workspace needs keyboard use, in-place updates,
dialogs and phone layouts, without weakening the security model.

## Decision (proposed)

1. **Server-first.** Pages are server components that call the API on the server with the session's token. The
   browser talks only to the website (`connect-src 'self'`).
2. **The URL is the screen state** (tab, filters, search, sort, page, open item). Back, refresh, links and saved views
   all work from it.
3. **Writes go through same-origin route handlers**, one per command, with the existing origin check, idempotency key
   and error mapping. Client components post with `fetch` and refresh; without JavaScript the same form posts and
   redirects. No Server Actions (one write pattern only).
4. **The API is the only source of permissions:** navigation from `/me` permissions (G-8, proposed), buttons from
   `permittedActions`, amounts only when returned. The web app never holds the role table.
5. **No optimistic updates** for money, holds or ownership: the screen shows only what the API saved. A failed save
   keeps what the person typed and retries with the same idempotency key.
6. **In-repo component library** on the existing Tailwind tokens; no UI framework dependency; no inline styles and no
   web-font services (CSP).
7. **Every screen ships with browser tests** (Playwright, real API and PostgreSQL, synthetic data), axe checks, the
   three widths (1280, 820, 390 px) and the performance budgets in the plan.

## Options not chosen

- **A client data library with the browser calling the API** (for example with tokens in the browser): breaks
  ADR-014 and the session model.
- **Server Actions:** a second write path next to the route handlers.
- **A third-party component framework:** more weight than the few components needed, and harder to keep within the
  strict CSP.

## Consequences

- Fast, safe screens that work without JavaScript for the basic path; slightly more code for client components that
  post and refresh.
- One more small API change before building (G-8).
- UX-01 findings may change screens, but not these rules unless a new ADR says so.
