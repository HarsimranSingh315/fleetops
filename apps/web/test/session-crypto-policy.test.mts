// ID-2 (#65): session encryption and lifetime rules. Pure tests, no database.
import assert from "node:assert/strict";
import { randomBytes } from "node:crypto";
import { describe, it } from "node:test";

import { decrypt, encrypt, hashSessionId, parseKey } from "../src/lib/session/crypto.ts";
import { expiresAt, isExpired, isPrivileged } from "../src/lib/session/policy.ts";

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
