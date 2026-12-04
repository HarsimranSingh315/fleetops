// ID-2 (#65): the PostgreSQL session store against a real database, connected as fleetops_web.
// Runs when WEB_SESSION_TEST_DATABASE_URL is set (CI end-to-end job sets it and REQUIRE_DB_TESTS=1,
// so these can't be skipped silently there).
import assert from "node:assert/strict";
import { randomBytes, randomUUID } from "node:crypto";
import { after, before, describe, it } from "node:test";

import pg from "pg";

import { hashSessionId } from "../src/lib/session/crypto.ts";
import { PostgresSessionStore } from "../src/lib/session/postgres-store.ts";

const url = process.env.WEB_SESSION_TEST_DATABASE_URL;
if (!url && process.env.REQUIRE_DB_TESTS === "1") {
  throw new Error("WEB_SESSION_TEST_DATABASE_URL is required here (REQUIRE_DB_TESTS=1)");
}
const ISSUER = "https://issuer.fleetops.test/";
const MIN = 60_000;

type SessionLike = Parameters<PostgresSessionStore["set"]>[1];

function session(sub: string, extra: Record<string, unknown> = {}, createdAtSeconds = Math.floor(Date.now() / 1000)): SessionLike {
  return {
    user: { sub },
    tokenSet: { accessToken: "eyJ-secret-access-token", refreshToken: "secret-refresh-token", expiresAt: 0 },
    internal: { sid: `sid-${randomUUID()}`, createdAt: createdAtSeconds },
    ...extra,
  } as unknown as SessionLike;
}

describe("PostgreSQL session store (ADR-0018)", { skip: url ? false : "WEB_SESSION_TEST_DATABASE_URL not set" }, () => {
  let pool: pg.Pool;
  let clock = new Date();
  let store: PostgresSessionStore;
  const key = randomBytes(32);

  before(() => {
    pool = new pg.Pool({ connectionString: url, max: 4 });
    store = new PostgresSessionStore({ pool, key, issuer: ISSUER, now: () => clock, log: () => {}, cleanupEvery: 0 });
  });
  after(async () => {
    await pool.end();
  });

  it("SEC13_storesOnlyAHashAndEncryptedData", async () => {
    clock = new Date();
    const id = randomUUID();
    await store.set(id, session("auth0|hash-check"));
    const raw = await pool.query("SELECT id_hash, data FROM web_session.session WHERE id_hash = $1", [hashSessionId(id)]);
    assert.equal(raw.rowCount, 1);
    const none = await pool.query("SELECT 1 FROM web_session.session WHERE id_hash = $1", [id]);
    assert.equal(none.rowCount, 0);
    const bytes = (raw.rows[0].data as Buffer).toString("latin1");
    assert.ok(!bytes.includes("eyJ-secret-access-token"));
    assert.ok(!bytes.includes("secret-refresh-token"));
    assert.equal((await store.get(id))?.user.sub, "auth0|hash-check");
  });

  it("SEC13_deletedSessionCannotBeReplayedOrRevived", async () => {
    clock = new Date();
    const id = randomUUID();
    await store.set(id, session("auth0|replay"));
    await store.delete(id);
    assert.equal(await store.get(id), null);
    // A request still in flight tries to roll the session after logout: refused.
    assert.equal(await store.update(id, session("auth0|replay")), false);
    assert.equal(await store.get(id), null);
  });

  it("PLT03_idleAndAbsoluteLimitsAreEnforcedOnRead", async () => {
    const start = new Date();
    clock = start;
    const standard = randomUUID();
    const privileged = randomUUID();
    await store.set(standard, session("auth0|standard", {}, Math.floor(start.getTime() / 1000)));
    await store.set(privileged, session("auth0|privileged", { fleetops: { privileged: true } }, Math.floor(start.getTime() / 1000)));
    clock = new Date(start.getTime() + 31 * MIN);
    assert.ok(await store.get(standard), "standard session survives 31 minutes idle");
    assert.equal(await store.get(privileged), null, "privileged session ends after 30 minutes idle");
    clock = new Date(start.getTime() + 8 * 60 * MIN + MIN);
    assert.equal(await store.get(standard), null, "standard session ends after 8 hours idle");
  });

  it("PLT03_privilegedAbsoluteLimitHoldsEvenWhenActive", async () => {
    const start = new Date();
    clock = start;
    const id = randomUUID();
    const s = session("auth0|busy-owner", { fleetops: { privileged: true } }, Math.floor(start.getTime() / 1000));
    await store.set(id, s);
    for (let minutes = 20; minutes < 12 * 60; minutes += 20) {
      clock = new Date(start.getTime() + minutes * MIN);
      assert.equal(await store.update(id, s), true, `still active at ${minutes} minutes`);
    }
    clock = new Date(start.getTime() + 12 * 60 * MIN);
    assert.equal(await store.get(id), null);
  });

  it("SEC13_signOutEverywhereEndsEverySessionOfThatPersonOnly", async () => {
    clock = new Date();
    const sub = `auth0|everywhere-${randomUUID()}`;
    const mine = [randomUUID(), randomUUID(), randomUUID()];
    const someoneElse = randomUUID();
    for (const id of mine) {
      await store.set(id, session(sub));
    }
    await store.set(someoneElse, session(`auth0|other-${randomUUID()}`));
    assert.equal(await store.revokeAllForUser(sub), 3);
    for (const id of mine) {
      assert.equal(await store.get(id), null);
    }
    assert.ok(await store.get(someoneElse));
  });

  it("SEC13_logoutTokenFromAnotherIssuerIsIgnored", async () => {
    clock = new Date();
    const id = randomUUID();
    const s = session(`auth0|lt-${randomUUID()}`);
    await store.set(id, s);
    await store.deleteByLogoutToken({ iss: "https://evil.example/", sub: s.user.sub });
    assert.ok(await store.get(id));
    await store.deleteByLogoutToken({ iss: ISSUER, sid: s.internal.sid });
    assert.equal(await store.get(id), null);
  });

  it("SEC13_tamperedRowIsTreatedAsSignedOut", async () => {
    clock = new Date();
    const id = randomUUID();
    await store.set(id, session("auth0|tamper"));
    await pool.query("UPDATE web_session.session SET data = set_byte(data, 40, (get_byte(data, 40) + 1) % 256) WHERE id_hash = $1", [hashSessionId(id)]);
    assert.equal(await store.get(id), null);
  });

  it("SEC13_cleanupRemovesOnlyExpiredSessions", async () => {
    const start = new Date();
    clock = start;
    const old = randomUUID();
    await store.set(old, session("auth0|old", { fleetops: { privileged: true } }, Math.floor(start.getTime() / 1000)));
    clock = new Date(start.getTime() + 31 * MIN);
    const fresh = randomUUID();
    await store.set(fresh, session("auth0|fresh"));
    assert.ok((await store.cleanupExpired()) >= 1);
    const left = await pool.query("SELECT id_hash FROM web_session.session WHERE id_hash = ANY($1)", [[hashSessionId(old), hashSessionId(fresh)]]);
    assert.deepEqual(left.rows.map((r) => r.id_hash), [hashSessionId(fresh)]);
  });

  it("SEC13_refreshLockLetsOnlyOneRequestRefreshAtATime", async () => {
    let inside = 0;
    let maxInside = 0;
    const work = async () => {
      inside += 1;
      maxInside = Math.max(maxInside, inside);
      await new Promise((resolve) => setTimeout(resolve, 50));
      inside -= 1;
    };
    await Promise.all([1, 2, 3].map(() => store.withRefreshLock("same-session", work)));
    assert.equal(maxInside, 1);
  });

  it("SEC13_databaseDownMeansSignedOutNotLetIn", async () => {
    const deadPool = new pg.Pool({ connectionString: "postgres://fleetops_web:x@127.0.0.1:1/fleetops", connectionTimeoutMillis: 500 });
    const down = new PostgresSessionStore({ pool: deadPool, key, issuer: ISSUER, log: () => {} });
    assert.equal(await down.get(randomUUID()), null);
    await assert.rejects(down.set(randomUUID(), session("auth0|down")));
    await deadPool.end();
  });
});
