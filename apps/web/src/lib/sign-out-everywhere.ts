import type { PostgresSessionStore } from "./session/postgres-store.ts";

type Revoke = (refreshTokens: string[]) => Promise<{ revoked: number; failed: number }>;

/**
 * "Sign out on every device" in three steps, so the identity provider is never called while a database
 * connection or transaction is held (FND-16 follow-up, review of PR #74):
 *   1. end every FleetOps session of the person and record it, in one committed transaction;
 *   2. revoke the refresh tokens those sessions held, at the identity provider (best effort);
 *   3. record how many revocations the provider answered OK or failed (a separate audit event).
 * A slow or failing provider can't delay other sign-ins or undo step 1.
 */
export async function signOutEverywhere(
  store: Pick<PostgresSessionStore, "revokeAllForUser" | "recordRevocationResult">,
  sub: string,
  revoke: Revoke,
): Promise<{ ended: number; revoked: number; failed: number }> {
  const { ended, refreshTokens } = await store.revokeAllForUser(sub);
  if (refreshTokens.length === 0) {
    return { ended, revoked: 0, failed: 0 };
  }
  let outcome: { revoked: number; failed: number };
  try {
    outcome = await revoke(refreshTokens);
  } catch {
    outcome = { revoked: 0, failed: refreshTokens.length };
  }
  await store.recordRevocationResult(sub, outcome.revoked, outcome.failed);
  return { ended, ...outcome };
}
