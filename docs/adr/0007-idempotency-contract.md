# ADR-0007: One idempotency mechanism for every critical command

- **Status:** Accepted (founder merged PR #76, 5 Dec 2026)
- **Date:** 2026-12-05
- **Deciders:** Founder (approver); Claude (author)
- **Requirements:** CR-14 (planning pack, "Idempotency contract"); FND-11 (#15)

## Context

Carriers will retry. A phone loses its signal after pressing "Issue invoice", a browser resubmits a
form, a proxy retries a request whose answer it lost. For a critical command (assigning a truck,
issuing an invoice, approving a settlement) running twice is a business error: two invoices, two
payments, a double booking.

CR-14 fixes the contract for all of them: client key, fingerprint, storage in the same transaction,
replay, 422 for a reused key, waiting or 409 for parallel requests, nothing stored on rollback, and
7-day retention. This ADR records how it is built once. Business-level uniqueness constraints still
come first; keys are the second line.

## Decision

- **One shared component:** `ca.fleetops.shared.idempotency.IdempotentCommands`, used by every
  critical command. A command passes its operation name, the `Idempotency-Key` header, its request,
  its path parameters, a permission check and the work itself.
- **Fingerprint:** SHA-256 over a canonical form of the body plus the path parameters. Object fields
  are sorted by name at every level, so the same request with its fields in another order replays
  instead of getting a false 422. Array order and values still count (review of PR #76).
- **One table:** `fleetops.idempotency_key`, a tenant table with row-level security forced. A key is
  unique per (organization, person, operation, key) and stores:
  - the fingerprint;
  - the response status;
  - the response body as text, so a replay is byte-for-byte the same.
- **One transaction, in this order:**
  1. Re-check the caller's current permission. Access rules have already run, so someone who may not
     run the command never gets a key error, and someone who lost the permission never gets a stored
     response.
  2. Validate the key: missing or malformed gives 400 `IDEMPOTENCY_KEY_REQUIRED`.
  3. Claim the key with `INSERT ... ON CONFLICT DO UPDATE ... WHERE created_at < now() - 7 days`:
     - a second request with the same key waits on the unique index while the first runs;
     - `lock_timeout` stops the wait after 5 s, and the answer is 409 `REQUEST_IN_PROGRESS`;
     - an expired key is taken over in the same statement, so it works again without the purge.
  4. If the key is already used: the same fingerprint replays the stored response with
     `Idempotent-Replay: true`; a different one gets 422 `IDEMPOTENCY_KEY_REUSED`.
  5. Otherwise run the work and store the response. Both commit together: on rollback nothing is
     stored, and a retry runs normally.
- **Retention:** 7 days. Until a scheduled job exists (ADR-011), the operator runs
  `scripts/purge-idempotency-keys.sh`. It deletes only expired keys, through an operator-only
  function. The API role can't delete keys.
- **First user:** `POST /api/v1/invitations`. The website's invite form sends a new key each time it is
  shown.

## Options considered

| Option | Pros | Cons | Why not chosen |
| --- | --- | --- | --- |
| Key row marked "in progress", committed before the work, updated after | A crashed request is visible | Two transactions, so a crash leaves a stuck key that needs clean-up; more states | CR-14 asks for one transaction, and the unique index gives the waiting for free |
| Servlet filter that caches whole HTTP responses | Covers every endpoint at once | Runs outside the business transaction (it can't be atomic with the change), and caches what it shouldn't | Not atomic; CR-14 requires the same transaction |
| Advisory locks on a hash of the key | No table write until the work is done | Hash collisions; the lock and the stored response are separate | The unique index is simpler and exact |
| Redis or another external store | Fast | A second system, and not atomic with PostgreSQL | ADR-001: no Redis without a measured need |

## Consequences

- Each new critical command calls `IdempotentCommands.run` and gets the four required tests: lost
  response, changed body, parallel requests, retry after rollback. Their names start with the command's
  requirement ID.
- Clients must send a key on these commands. The website creates one per form shown.
- **Limit: work outside the database can't be undone.** For invitations, the email is handed to the
  mail server before the database commits. If the database then rolls back, that email has already
  gone, and a retry can send another one. After a successful commit, a retry replays the stored response
  and does not call the mail sender again. Reliable delivery (sending after commit through the outbox, ADR-011) is a separate
  issue.
- Stored responses can hold personal data, such as the invitee's email in an invitation. It is the
  same data as the record itself and is kept no longer than 7 days, plus the time until the next purge.
- **Revisit if:** keys must be shared across people (for example the driver offline queue, CR-20), or
  the purge job moves to the worker.
