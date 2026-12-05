// ID-2 (#65): session encryption and lifetime rules. Pure tests, no database.
import assert from "node:assert/strict";
import { randomBytes } from "node:crypto";
import { describe, it } from "node:test";

import { decrypt, encrypt, hashSessionId, parseKey } from "../src/lib/session/crypto.ts";
import { expiresAt, isExpired, isPrivileged } from "../src/lib/session/policy.ts";
import { mergeSessions } from "../src/lib/session/postgres-store.ts";

const key = randomBytes(32);
const MIN = 60_000;
const HOUR = 60 * MIN;
const DAY = 24 * HOUR;

describe("session encryption (ADR-0018)", () => {
  it("SEC13_sessionIdIsStoredOnlyAsAHash", () => {
    const hash = hashSessionId("abc123");
    assert.match(hash, /^[0-9a-f]{64}$/);
    assert.ok(!hash.includes("abc123"));
  });

  it("SEC13_tokensAreUnreadableAtRestAndRoundTrip", () => {
    const secret = JSON.stringify({ tokenSet: { accessToken: "eyJ-access", refreshToken: "refresh-xyz" } });
    const blob = encrypt(secret, key, "h1");
    assert.ok(!blob.toString("latin1").includes("eyJ-access"));
    assert.ok(!blob.toString("latin1").includes("refresh-xyz"));
    assert.equal(decrypt(blob, key, "h1"), secret);
  });

  it("SEC13_tamperedSessionDataIsRefused", () => {
    const blob = encrypt("{\"a\":1}", key, "h1");
    blob[blob.length - 1] = (blob[blob.length - 1] ?? 0) ^ 0xff;
    assert.throws(() => decrypt(blob, key, "h1"));
  });

  it("SEC13_sessionDataCopiedToAnotherSessionIsRefused", () => {
    assert.throws(() => decrypt(encrypt("{}", key, "h1"), key, "h2"));
  });

  it("SEC13_wrongKeyIsRefused", () => {
    assert.throws(() => decrypt(encrypt("{}", key, "h1"), randomBytes(32), "h1"));
  });

  it("SEC13_encryptionKeyMustBe32Bytes", () => {
    assert.throws(() => parseKey(undefined));
    assert.throws(() => parseKey("abc"));
    assert.equal(parseKey("a".repeat(64)).length, 32);
  });
});

describe("session lifetimes (identity plan 10.1)", () => {
  const start = new Date("2026-12-04T08:00:00Z");
  const at = (ms: number) => new Date(start.getTime() + ms);

  it("PLT03_standardSessionEndsAfter8HoursIdle", () => {
    assert.equal(isExpired(start, start, false, at(8 * HOUR - MIN)), false);
    assert.equal(isExpired(start, start, false, at(8 * HOUR)), true);
  });

  it("PLT03_standardSessionEndsAfter7DaysEvenIfActive", () => {
    assert.equal(isExpired(start, at(7 * DAY - MIN), false, at(7 * DAY - 1)), false);
    assert.equal(isExpired(start, at(7 * DAY - MIN), false, at(7 * DAY)), true);
  });

  it("PLT03_privilegedSessionEndsAfter30MinutesIdle", () => {
    assert.equal(isExpired(start, start, true, at(29 * MIN)), false);
    assert.equal(isExpired(start, start, true, at(30 * MIN)), true);
  });

  it("PLT03_privilegedSessionEndsAfter12HoursEvenIfActive", () => {
    assert.equal(isExpired(start, at(12 * HOUR - MIN), true, at(12 * HOUR)), true);
  });

  it("PLT03_strictestPolicyWinsForMixedRoles", () => {
    assert.equal(isPrivileged(["dispatcher"]), false);
    assert.equal(isPrivileged(["dispatcher", "accounting"]), true);
    assert.equal(isPrivileged(["driver", "owner"]), true);
  });

  it("PLT03_cleanupTimeIsTheEarlierLimit", () => {
    assert.deepEqual(expiresAt(start, at(7 * DAY - HOUR), false), at(7 * DAY));
    assert.deepEqual(expiresAt(start, start, true), at(30 * MIN));
  });
});

describe("Merging concurrent session writes (ADR-0018)", () => {
  type S = Parameters<typeof mergeSessions>[0];
  const base = (refreshToken: string, expiresAt: number, fleetops: Record<string, unknown>) =>
    ({
      user: { sub: "auth0|merge", name: refreshToken },
      tokenSet: { accessToken: `a-${refreshToken}`, refreshToken, expiresAt },
      internal: { sid: "sid-1", createdAt: 100 },
      fleetops,
    }) as unknown as S;

  it("SEC13_mergeKeepsTheNewestTokens", () => {
    const original = base("rt-1", 1000, {});
    const refreshed = mergeSessions(original, base("rt-2", 2000, {}));
    assert.equal(refreshed.tokenSet.refreshToken, "rt-2");
    assert.equal(refreshed.user.name, "rt-2");
    // The copy read before the refresh arrives late.
    assert.equal(mergeSessions(refreshed, original).tokenSet.refreshToken, "rt-2");
    // Same refresh token, newer access token (rotation off): the later expiry wins.
    assert.equal(mergeSessions(refreshed, base("rt-2", 3000, {})).tokenSet.expiresAt, 3000);
    assert.equal(mergeSessions(base("rt-2", 3000, {}), refreshed).tokenSet.expiresAt, 3000);
  });

  it("SEC13_mergeRecognisesARotatedRefreshTokenEvenWhenExpiryTimesTie", () => {
    // Two refreshes in the same second: same expiresAt, different refresh tokens.
    const first = base("rt-1", 1000, {});
    const second = mergeSessions(first, base("rt-2", 1000, {}));
    assert.equal(second.tokenSet.refreshToken, "rt-2");
    const third = mergeSessions(second, base("rt-3", 1000, {}));
    assert.equal(third.tokenSet.refreshToken, "rt-3");
    // Late copies holding rt-1 or rt-2 (already rotated away) can't bring them back.
    assert.equal(mergeSessions(third, base("rt-1", 1000, {})).tokenSet.refreshToken, "rt-3");
    assert.equal(mergeSessions(third, base("rt-2", 5000, {})).tokenSet.refreshToken, "rt-3");
    // Only hashes are remembered, never the tokens.
    assert.ok(!JSON.stringify(third).includes("\"rt-1\""));
  });

  it("PLT02_mergeKeepsTheLatestOrganizationChoiceAndStricterLimits", () => {
    const stored = base("rt-1", 1000, { organizationId: "org-b", changedAt: 20, privileged: true });
    // A refresh (new token rt-2) that started before the organization switch.
    const older = base("rt-2", 2000, { organizationId: "org-a", changedAt: 10, privileged: false });
    const merged = mergeSessions(stored, older);
    assert.equal((merged.fleetops as { organizationId: string }).organizationId, "org-b");
    assert.equal((merged.fleetops as { privileged: boolean }).privileged, true);
    assert.equal(merged.tokenSet.refreshToken, "rt-2");
    const newer = base("rt-1", 1000, { organizationId: "org-c", changedAt: 30 });
    assert.equal((mergeSessions(stored, newer).fleetops as { organizationId: string }).organizationId, "org-c");
  });

  it("PLT03_mergeNeverChangesWhenTheSessionStarted", () => {
    const stored = base("rt-1", 1000, {});
    const forged = { ...base("rt-2", 2000, {}), internal: { sid: "sid-1", createdAt: 999_999 } } as unknown as S;
    assert.equal(mergeSessions(stored, forged).internal.createdAt, 100);
  });
});

describe("What an API answer means for the website", () => {
  it("PLT03_refusedTokenIsShownNotLoopedBackToSignIn", async () => {
    const { kindForStatus } = await import("../src/lib/api-status.ts");
    assert.equal(kindForStatus(200), "ok");
    assert.equal(kindForStatus(401), "refused");
    assert.equal(kindForStatus(403), "no-access");
    assert.equal(kindForStatus(404), "not-found");
    assert.equal(kindForStatus(500), "unavailable");
    assert.equal(kindForStatus(503), "unavailable");
  });
});
