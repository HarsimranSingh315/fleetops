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
  let lockPool: pg.Pool;
  let clock = new Date();
  let store: PostgresSessionStore;
  const key = randomBytes(32);

  before(() => {
    pool = new pg.Pool({ connectionString: url, max: 4 });
    lockPool = new pg.Pool({ connectionString: url, max: 2 });
    store = new PostgresSessionStore({ pool, lockPool, key, issuer: ISSUER, now: () => clock, log: () => {}, cleanupEvery: 0 });
  });
  after(async () => {
    await pool.end();
    await lockPool.end();
  });

  /** A store with its own small pools, like one website process. */
  function processStore(sessionConnections: number, lockConnections: number, extra: { cleanupEvery?: number } = {}) {
    const p = new pg.Pool({ connectionString: url, max: sessionConnections, connectionTimeoutMillis: 5000 });
    const l = new pg.Pool({ connectionString: url, max: lockConnections, connectionTimeoutMillis: 5000 });
    const s = new PostgresSessionStore({ pool: p, lockPool: l, key, issuer: ISSUER, now: () => clock, log: () => {}, cleanupEvery: 0, ...extra });
    return { store: s, end: async () => { await p.end(); await l.end(); } };
  }

  function withTokens(base: SessionLike, refreshToken: string, expiresAt: number): SessionLike {
    return { ...base, tokenSet: { accessToken: `access-${refreshToken}`, refreshToken, expiresAt } } as SessionLike;
  }

  function withinSeconds<T>(seconds: number, work: Promise<T>): Promise<T> {
    let timer: NodeJS.Timeout | undefined;
    const timeout = new Promise<never>((_, reject) => {
      timer = setTimeout(() => reject(new Error(`did not finish within ${seconds}s (deadlock?)`)), seconds * 1000);
    });
    return Promise.race([work, timeout]).finally(() => clearTimeout(timer));
  }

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
    const ended = await store.revokeAllForUser(sub);
    assert.equal(ended.ended, 3);
    // Returned so the website can revoke them at the identity provider (all three sessions held the same one).
    assert.deepEqual(ended.refreshTokens, ["secret-refresh-token"]);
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
    const deadLocks = new pg.Pool({ connectionString: "postgres://fleetops_web:x@127.0.0.1:1/fleetops", connectionTimeoutMillis: 500 });
    const down = new PostgresSessionStore({ pool: deadPool, lockPool: deadLocks, key, issuer: ISSUER, log: () => {} });
    assert.equal(await down.get(randomUUID()), null);
    await assert.rejects(down.set(randomUUID(), session("auth0|down")));
    await assert.rejects(down.withRefreshLock("k", async () => "never"));
    await deadPool.end();
    await deadLocks.end();
  });

  it("SEC13_olderCopyCannotPutBackARotatedRefreshToken", async () => {
    clock = new Date();
    const id = randomUUID();
    const t = Math.floor(Date.now() / 1000);
    const original = withTokens(session(`auth0|stale-${randomUUID()}`), "rt-1", t + 30);
    await store.set(id, original);
    // Request A refreshes: Auth0 rotates rt-1 into rt-2.
    assert.equal(await store.update(id, withTokens(original, "rt-2", t + 900)), true);
    // Request B (rolling middleware, or the organization switch) still holds the copy it read before.
    assert.equal(await store.update(id, { ...original, fleetops: { changedAt: Date.now() } } as SessionLike), true);
    const stored = await store.get(id);
    assert.equal(stored?.tokenSet.refreshToken, "rt-2");
    assert.equal(stored?.tokenSet.expiresAt, t + 900);
  });

  it("PLT02_organizationChoiceSurvivesAConcurrentOlderWrite", async () => {
    clock = new Date();
    const id = randomUUID();
    const t = Math.floor(Date.now() / 1000);
    const original = withTokens(session(`auth0|org-${randomUUID()}`, { fleetops: { organizationId: "org-a", changedAt: 1000 } }), "rt-1", t + 30);
    await store.set(id, original);
    await store.update(id, { ...original, fleetops: { organizationId: "org-b", changedAt: 2000 } } as SessionLike);
    // A refresh that started before the switch: newer tokens, older organization choice.
    await store.update(id, withTokens(original, "rt-2", t + 900));
    const stored = await store.get(id);
    assert.equal((stored?.fleetops as { organizationId?: string }).organizationId, "org-b");
    assert.equal(stored?.tokenSet.refreshToken, "rt-2");
  });

  it("SEC13_overlappingRequestsWithRotationNeverReuseARefreshToken", async () => {
    // Several website processes, many overlapping requests, refresh token rotation with reuse detection,
    // and rolling writes of stale copies: the website must only ever present the newest refresh token.
    clock = new Date();
    const id = randomUUID();
    const sub = `auth0|rotation-${randomUUID()}`;
    await store.set(id, withTokens(session(sub), "rt-0", 0));
    let issued = 0;
    const consumed = new Set<string>();
    const provider = async (refreshToken: string) => {
      assert.ok(!consumed.has(refreshToken), `refresh token ${refreshToken} was used twice (reuse detection would revoke the grant)`);
      consumed.add(refreshToken);
      await new Promise((resolve) => setTimeout(resolve, 5));
      issued += 1;
      return { refreshToken: `rt-${issued}`, expiresAt: Math.floor(Date.now() / 1000) + issued * 10 };
    };
    const processes = [processStore(2, 1), processStore(2, 1), processStore(2, 1)];
    const request = async (n: number) => {
      const s = processes[n % processes.length].store;
      const seen = await s.get(id); // what the rolling middleware read at the start of the request
      assert.ok(seen);
      await s.withRefreshLock(sub, async () => {
        const latest = await s.get(id);
        if (latest && latest.tokenSet.refreshToken === seen!.tokenSet.refreshToken) {
          const next = await provider(latest.tokenSet.refreshToken!);
          await s.update(id, withTokens(latest, next.refreshToken, next.expiresAt));
        }
      });
      await s.update(id, seen!); // the rolling write of the stale copy, after someone else refreshed
    };
    try {
      await withinSeconds(20, Promise.all(Array.from({ length: 24 }, (_, n) => request(n))));
    } finally {
      await Promise.all(processes.map((p) => p.end()));
    }
    assert.ok(issued >= 1);
    assert.equal((await store.get(id))?.tokenSet.refreshToken, `rt-${issued}`);
  });

  it("SEC13_refreshLocksCannotUseUpTheSessionConnections", async () => {
    // One process at its configured limits: 5 session connections and 3 lock connections, as in auth.ts.
    // 20 overlapping refreshes over 8 people; each needs session connections while holding its lock.
    clock = new Date();
    const one = processStore(5, 3);
    try {
      const ids = Array.from({ length: 8 }, () => randomUUID());
      for (const id of ids) await one.store.set(id, session(`auth0|pool-${id}`));
      let done = 0;
      await withinSeconds(15, Promise.all(Array.from({ length: 20 }, (_, n) => {
        const id = ids[n % ids.length];
        return one.store.withRefreshLock(`person-${id}`, async () => {
          const current = await one.store.get(id);
          await new Promise((resolve) => setTimeout(resolve, 20));
          await one.store.update(id, current!);
          done += 1;
        });
      })));
      assert.equal(done, 20);
    } finally {
      await one.end();
    }
  });

  it("SEC13_refreshLockAlsoHoldsAcrossWebsiteProcesses", async () => {
    const a = processStore(1, 1);
    const b = processStore(1, 1);
    let inside = 0;
    let maxInside = 0;
    const work = async () => {
      inside += 1;
      maxInside = Math.max(maxInside, inside);
      await new Promise((resolve) => setTimeout(resolve, 50));
      inside -= 1;
    };
    try {
      await Promise.all([a, b, a, b].map((p) => p.store.withRefreshLock("shared-session", work)));
    } finally {
      await a.end();
      await b.end();
    }
    assert.equal(maxInside, 1);
  });

  it("PLT03_cleanupAlsoRunsAutomaticallyOnUpdates", async () => {
    const start = new Date();
    clock = start;
    const counting = processStore(2, 1, { cleanupEvery: 3 });
    try {
      const expired = randomUUID();
      await store.set(expired, session("auth0|auto-old", { fleetops: { privileged: true } }, Math.floor(start.getTime() / 1000)));
      clock = new Date(start.getTime() + 31 * MIN);
      const live = randomUUID();
      await store.set(live, session("auth0|auto-live"));
      const current = (await counting.store.get(live))!;
      // Three rolling updates and no new sign-ins: the third write triggers the cleanup.
      for (let i = 0; i < 3; i += 1) assert.equal(await counting.store.update(live, current), true);
      const left = await pool.query("SELECT 1 FROM web_session.session WHERE id_hash = $1", [hashSessionId(expired)]);
      assert.equal(left.rowCount, 0);
    } finally {
      await counting.end();
    }
  });
});
