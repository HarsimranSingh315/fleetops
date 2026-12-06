// FND-16 (#20), SEC-08: the website's session events reach the audit log, committed with the session
// change, holding who and when only. The store runs as fleetops_web (it can only call
// web_session.record_session_event); an administrator connection creates the synthetic person and reads
// the log. Runs when both URLs are set (CI end-to-end job, REQUIRE_DB_TESTS=1).
import assert from "node:assert/strict";
import { randomBytes, randomUUID } from "node:crypto";
import { after, before, describe, it } from "node:test";

import pg from "pg";

import { PostgresSessionStore } from "../src/lib/session/postgres-store.ts";

const webUrl = process.env.WEB_SESSION_TEST_DATABASE_URL;
const adminUrl = process.env.AUDIT_ADMIN_TEST_DATABASE_URL;
if ((!webUrl || !adminUrl) && process.env.REQUIRE_DB_TESTS === "1") {
  throw new Error("WEB_SESSION_TEST_DATABASE_URL and AUDIT_ADMIN_TEST_DATABASE_URL are required here (REQUIRE_DB_TESTS=1)");
}
const ISSUER = "https://issuer.fleetops.test/";

type SessionLike = Parameters<PostgresSessionStore["set"]>[1];

function session(sub: string): SessionLike {
  return {
    user: { sub },
    tokenSet: { accessToken: "eyJ-secret-access-token", refreshToken: `secret-refresh-${randomUUID()}`, expiresAt: 0 },
    internal: { sid: `sid-${randomUUID()}`, createdAt: Math.floor(Date.now() / 1000) },
  } as unknown as SessionLike;
}

describe("Session audit events (FND-16)", { skip: webUrl && adminUrl ? false : "database URLs not set" }, () => {
  let pool: pg.Pool;
  let lockPool: pg.Pool;
  let admin: pg.Pool;
  let store: PostgresSessionStore;

  before(() => {
    pool = new pg.Pool({ connectionString: webUrl, max: 3 });
    lockPool = new pg.Pool({ connectionString: webUrl, max: 1 });
    admin = new pg.Pool({ connectionString: adminUrl, max: 2 });
    store = new PostgresSessionStore({ pool, lockPool, key: randomBytes(32), issuer: ISSUER, log: () => {}, cleanupEvery: 0 });
  });
  after(async () => {
    await pool.end();
    await lockPool.end();
    await admin.end();
  });

  /** A synthetic FleetOps person with a sign-in identity; returns the user id. */
  async function person(sub: string): Promise<string> {
    const id = randomUUID();
    await admin.query("INSERT INTO fleetops.user_account (id, email, display_name) VALUES ($1, $2, 'Synthetic Person')",
      [id, `${id}@example.test`]);
    await admin.query("INSERT INTO fleetops.external_identity (issuer, subject, user_id) VALUES ($1, $2, $3)", [ISSUER, sub, id]);
    return id;
  }

  async function events(userId: string): Promise<{ action: string; organization_id: string | null; details: Record<string, unknown> }[]> {
    const result = await admin.query(
      "SELECT action, organization_id, details FROM fleetops.audit_event WHERE actor_user_id = $1 ORDER BY occurred_at, id",
      [userId]);
    return result.rows;
  }

  it("SEC08_signInAndSignOutAreRecordedWithWhoAndWhenOnly", async () => {
    const sub = `auth0|audit-${randomUUID()}`;
    const userId = await person(sub);
    const id = randomUUID();
    const signedIn = session(sub);
    await store.set(id, signedIn);
    await store.set(id, signedIn); // saving the same session again is not another sign-in
    await store.delete(id);
    await store.delete(id); // already gone: nothing more to record

    const found = await events(userId);
    assert.deepEqual(found.map((e) => e.action), ["session.signed_in", "session.signed_out"]);
    for (const event of found) {
      assert.equal(event.organization_id, null);
      assert.deepEqual(event.details, {});
    }
  });

  it("SEC08_signOutEverywhereRecordsSessionsEndedAndRevocationsOnly", async () => {
    const sub = `auth0|audit-${randomUUID()}`;
    const userId = await person(sub);
    await store.set(randomUUID(), session(sub));
    await store.set(randomUUID(), session(sub));

    let offered: string[] = [];
    const result = await store.revokeAllForUser(sub, async (tokens) => {
      offered = tokens;
      return { revoked: 1, failed: 1 };
    });
    assert.equal(result.ended, 2);
    assert.equal(offered.length, 2);

    const found = await events(userId);
    const everywhere = found.filter((e) => e.action === "session.signed_out_everywhere");
    assert.equal(everywhere.length, 1);
    assert.deepEqual(everywhere[0].details, { sessions_ended: 2, revocations_ok: 1, revocations_failed: 1 });
    const text = JSON.stringify(found);
    assert.ok(!text.includes("secret"), "no token in the audit log");
    assert.ok(!text.includes("@"), "no email address in the audit log");
  });

  it("SEC08_aFailedRevocationIsCountedNotHidden", async () => {
    const sub = `auth0|audit-${randomUUID()}`;
    const userId = await person(sub);
    await store.set(randomUUID(), session(sub));
    await store.revokeAllForUser(sub, async () => {
      throw new Error("provider down");
    });
    const everywhere = (await events(userId)).filter((e) => e.action === "session.signed_out_everywhere");
    assert.deepEqual(everywhere[0].details, { sessions_ended: 1, revocations_ok: 0, revocations_failed: 1 });
  });

  it("SEC08_withoutAFleetOpsAccountNothingIsRecorded", async () => {
    const sub = `auth0|no-account-${randomUUID()}`;
    const id = randomUUID();
    await store.set(id, session(sub));
    await store.delete(id);
    const count = await admin.query(
      "SELECT count(*)::int AS n FROM fleetops.audit_event e JOIN fleetops.external_identity i ON i.user_id = e.actor_user_id WHERE i.subject = $1",
      [sub]);
    assert.equal(count.rows[0].n, 0);
  });

  it("SEC08_theWebsiteRoleCanOnlyCallItsOneFunction", async () => {
    for (const sql of [
      "SELECT count(*) FROM fleetops.audit_event",
      "INSERT INTO fleetops.audit_event (actor_kind, action, outcome) VALUES ('system', 'session.signed_in', 'succeeded')",
      "SELECT fleetops.record_refusal(gen_random_uuid(), NULL, 'POST /x', 'not-found')",
    ]) {
      await assert.rejects(pool.query(sql), (error: { code?: string }) => error.code === "42501", sql);
    }
    await assert.rejects(
      pool.query("SELECT web_session.record_session_event($1, 'x', 'request.refused')", [ISSUER]),
      (error: { code?: string }) => error.code === "22023",
    );
  });
});
