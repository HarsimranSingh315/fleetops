# Idempotency keys (operator procedure)

FND-11 (#15), CR-14, [ADR-0007](../../adr/0007-idempotency-contract.md).

## What they are

Critical commands need an `Idempotency-Key` header (a UUID v4). FleetOps stores each key with the
command's response, in the same database transaction as the change, so a retried request gets the
first answer again instead of running twice. Today one command uses it: creating an invitation. The
website's invite form sends a new key each time it is shown.

| Situation | Answer |
| --- | --- |
| Same key, same request, first one committed | The stored response again, with `Idempotent-Replay: true`. Nothing runs again: no second invitation, no second email |
| Same key, different request | 422 `IDEMPOTENCY_KEY_REUSED`, and nothing changes |
| Same key while the first request is still running | Waits for it; after 5 s, 409 `REQUEST_IN_PROGRESS` |
| The first request failed and rolled back | No key was stored, so the retry runs normally |
| Key missing or not a UUID v4 (for someone allowed to run the command) | 400 `IDEMPOTENCY_KEY_REQUIRED` |
| Not allowed to run the command | The same 403 or 404 as without a key. The permission is checked again before a stored response is returned |

**Known limit:** an invitation's email is handed to the mail server before the database commits. If the
database then rolls back, the email has already gone, and a retry can send another one. Reliable
delivery after commit is a separate issue (ADR-011).

## Keeping and deleting

Keys expire after 7 days. An expired key is treated as new straight away, even if it hasn't been
deleted. To free the space, until a scheduled job exists (ADR-011), run with database administrator
access to the environment:

```
bash scripts/purge-idempotency-keys.sh
```

Locally this uses the Docker database. Elsewhere, set `FLEETOPS_DB_ADMIN_PSQL` to a `psql` command for
that database. The script prints how many expired keys it deleted. It runs as `fleetops_operator`, and
only expired keys can be deleted (the database policy allows nothing else). The API role can't delete
keys at all.

A stored response can contain personal data (an invitation holds the invitee's email address). It is
the same data as the record itself and is gone at the first purge after 7 days. A suggested routine is
weekly, until the job exists.
