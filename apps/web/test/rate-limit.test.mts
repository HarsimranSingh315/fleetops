// FND-17 (#21, SEC-13): the website's rate limiter against a real database, as fleetops_web, with a
// controllable clock. Runs when WEB_SESSION_TEST_DATABASE_URL is set (CI end-to-end job).
import assert from "node:assert/strict";
import { randomBytes, randomUUID } from "node:crypto";
import { after, before, describe, it } from "node:test";

import pg from "pg";

import { clientAddressOf, limiterSettingsFromEnv, RateLimiter, tooManyAttempts, type Limit } from "../src/lib/rate-limit.ts";
import { contentSecurityPolicy, staticSecurityHeaders } from "../src/lib/security-headers.ts";

const url = process.env.WEB_SESSION_TEST_DATABASE_URL;

describe("Rate limiter without a database", () => {
  it("SEC13_testOnlySettingsAreRefusedInStagingAndProduction", () => {
    for (const environment of ["staging", "production"]) {
      assert.throws(() => limiterSettingsFromEnv({ FLEETOPS_ENVIRONMENT: environment, FLEETOPS_TEST_RATE_LIMIT_WINDOW_SECONDS: "30" }), /refused/);
      assert.throws(() => limiterSettingsFromEnv({ FLEETOPS_ENVIRONMENT: environment, FLEETOPS_TEST_RATE_LIMIT_MULTIPLIER: "100" }), /refused/);
    }
    assert.deepEqual(limiterSettingsFromEnv({ FLEETOPS_ENVIRONMENT: "production" }), {});
    assert.deepEqual(limiterSettingsFromEnv({ FLEETOPS_ENVIRONMENT: "local", FLEETOPS_TEST_RATE_LIMIT_WINDOW_SECONDS: "30" }), { windowSeconds: 30 });
  });

  it("SEC13_theAddressIsTrustedOnlyFromTheBoundary", () => {
    const env = { FLEETOPS_BOUNDARY_TOKEN: "a".repeat(64) };
    const from = (headers: Record<string, string>) => clientAddressOf(new Headers(headers), env);
    assert.equal(from({ "x-fleetops-boundary": "a".repeat(64), "x-fleetops-client-address": "203.0.113.7" }), "203.0.113.7");
    assert.equal(from({ "x-fleetops-boundary": "b".repeat(64), "x-fleetops-client-address": "203.0.113.7" }), "unknown");
    assert.equal(from({ "x-fleetops-client-address": "203.0.113.7" }), "unknown");
    assert.equal(clientAddressOf(new Headers({ "x-fleetops-boundary": "x", "x-fleetops-client-address": "1.2.3.4" }), {}), "unknown");
  });

  it("SEC13_aRefusalSaysWhenToTryAgain", async () => {
    const answer = tooManyAttempts(125);
    assert.equal(answer.status, 429);
    assert.equal(answer.headers.get("Retry-After"), "125");
    assert.match(await answer.text(), /Try again in 3 minutes/);
  });
});

describe("Security headers", () => {
  it("SEC14_productionPolicyOnlyRunsScriptsWithTheNonce", () => {
    const csp = contentSecurityPolicy("abc123", "https://example.auth0.test", { production: true, https: true });
    assert.match(csp, /script-src 'self' 'nonce-abc123' 'strict-dynamic'(;|$)/);
    assert.doesNotMatch(csp, /unsafe-inline|unsafe-eval/);
    for (const directive of ["object-src 'none'", "base-uri 'none'", "frame-ancestors 'none'",
      "form-action 'self' https://example.auth0.test", "upgrade-insecure-requests"]) {
      assert.ok(csp.includes(directive), directive);
    }
    assert.match(contentSecurityPolicy("n", null, { production: false, https: false }), /'unsafe-eval'/);
  });

  it("SEC14_strictTransportSecurityOnlyOverHttps", () => {
    assert.equal(staticSecurityHeaders({ production: true, https: true })["Strict-Transport-Security"], "max-age=31536000; includeSubDomains");
    assert.equal(staticSecurityHeaders({ production: true, https: false })["Strict-Transport-Security"], undefined);
  });
});

describe("Rate limiter (PostgreSQL)", { skip: url ? false : "WEB_SESSION_TEST_DATABASE_URL not set" }, () => {
  let pool: pg.Pool;
  let clock = new Date();
  let limiter: RateLimiter;
  const limit: Limit = { bucket: "unit-test", max: 3, windowSeconds: 60 };

  before(() => {
    pool = new pg.Pool({ connectionString: url, max: 3 });
    limiter = new RateLimiter({ pool, sessionKey: randomBytes(32), now: () => clock });
  });
  after(async () => {
    await pool.end();
  });

  it("SEC13_overTheLimitIsRefusedUntilTheWindowEnds", async () => {
    clock = new Date();
    const address = `203.0.113.${Math.floor(Math.random() * 200)}-${randomUUID()}`;
    for (let i = 1; i <= 3; i++) {
      assert.equal((await limiter.hit(limit, address)).allowed, true, `attempt ${i}`);
    }
    const refused = await limiter.hit(limit, address);
    assert.equal(refused.allowed, false);
    assert.equal(refused.retryAfterSeconds, 60);
    // Another address has its own count.
    assert.equal((await limiter.hit(limit, `${address}-other`)).allowed, true);
    clock = new Date(clock.getTime() + 30_000);
    assert.equal((await limiter.hit(limit, address)).retryAfterSeconds, 30);
    clock = new Date(clock.getTime() + 31_000);
    assert.equal((await limiter.hit(limit, address)).allowed, true, "a fresh window");
  });

  it("SEC13_onlyAKeyedHashIsStoredAndItIsDeletedAtTheNextCheckAfterItsWindow", async () => {
    clock = new Date();
    const address = "198.51.100.23";
    await limiter.hit(limit, address);
    const hash = limiter.keyHash(limit.bucket, address);
    const stored = await pool.query("SELECT key_hash FROM web_session.rate_limit WHERE bucket = $1 AND key_hash = $2", [limit.bucket, hash]);
    assert.equal(stored.rowCount, 1);
    const anyClear = await pool.query("SELECT count(*)::int AS n FROM web_session.rate_limit WHERE key_hash LIKE '%198.51%'");
    assert.equal(anyClear.rows[0].n, 0);
    // Someone else checks after the window: the expired row is gone.
    clock = new Date(clock.getTime() + 61_000);
    await limiter.hit(limit, `someone-else-${randomUUID()}`);
    const gone = await pool.query("SELECT count(*)::int AS n FROM web_session.rate_limit WHERE key_hash = $1", [hash]);
    assert.equal(gone.rows[0].n, 0);
  });

  it("SEC13_aTestMultiplierRaisesEveryLimit", async () => {
    const generous = new RateLimiter({ pool, sessionKey: randomBytes(32), now: () => clock, settings: { multiplier: 2 } });
    const subject = randomUUID();
    for (let i = 1; i <= 6; i++) {
      assert.equal((await generous.hit(limit, subject)).allowed, true);
    }
    assert.equal((await generous.hit(limit, subject)).allowed, false);
  });
});
