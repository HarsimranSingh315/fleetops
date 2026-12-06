import { createHmac, hkdfSync, timingSafeEqual } from "node:crypto";

import type { Pool } from "pg";

/**
 * FND-17 (#21, SEC-13): limits on FleetOps's own sign-in and invitation entry points. Password guessing
 * itself happens at Auth0, which locks accounts (Brute-force Protection, Suspicious IP Throttling).
 *
 * Counters live in PostgreSQL (web_session.rate_limit, founder decision). An address or invitation is
 * stored only as an HMAC with a key derived from the website's session key, never in clear. Every check
 * first deletes the rows whose window has ended, in the same transaction.
 */
export type Limit = { bucket: string; max: number; windowSeconds: number };

export const LIMITS = {
  signInStart: { bucket: "sign-in-start", max: 20, windowSeconds: 15 * 60 },
  signInCallback: { bucket: "sign-in-callback", max: 20, windowSeconds: 15 * 60 },
  invitation: { bucket: "invitation", max: 10, windowSeconds: 15 * 60 },
  loginSetup: { bucket: "login-setup", max: 10, windowSeconds: 15 * 60 },
  loginSetupPerInvitation: { bucket: "login-setup-invitation", max: 3, windowSeconds: 60 * 60 },
} satisfies Record<string, Limit>;

export type Verdict = { allowed: boolean; retryAfterSeconds: number };

/** Test-only settings. Refused in staging and production, so they can't weaken a real deployment. */
export type LimiterSettings = { windowSeconds?: number; multiplier?: number };

export function limiterSettingsFromEnv(env: Record<string, string | undefined> = process.env): LimiterSettings {
  const window = env.FLEETOPS_TEST_RATE_LIMIT_WINDOW_SECONDS;
  const multiplier = env.FLEETOPS_TEST_RATE_LIMIT_MULTIPLIER;
  if (!window && !multiplier) {
    return {};
  }
  if (["staging", "production"].includes(env.FLEETOPS_ENVIRONMENT ?? "")) {
    throw new Error("Test-only rate-limit settings are refused in staging and production");
  }
  const settings: LimiterSettings = {};
  if (window) {
    if (!/^\d{1,5}$/.test(window) || Number(window) < 1) {
      throw new Error("FLEETOPS_TEST_RATE_LIMIT_WINDOW_SECONDS must be a whole number of seconds");
    }
    settings.windowSeconds = Number(window);
  }
  if (multiplier) {
    if (!/^\d{1,4}$/.test(multiplier) || Number(multiplier) < 1) {
      throw new Error("FLEETOPS_TEST_RATE_LIMIT_MULTIPLIER must be a whole number");
    }
    settings.multiplier = Number(multiplier);
  }
  return settings;
}

export class RateLimiter {
  readonly #pool: Pool;
  readonly #key: Buffer;
  readonly #now: () => Date;
  readonly #settings: LimiterSettings;

  constructor(options: { pool: Pool; sessionKey: Buffer; now?: () => Date; settings?: LimiterSettings }) {
    this.#pool = options.pool;
    this.#key = Buffer.from(hkdfSync("sha256", options.sessionKey, Buffer.alloc(0), "fleetops rate-limit v1", 32));
    this.#now = options.now ?? (() => new Date());
    this.#settings = options.settings ?? {};
  }

  /** Keyed hash of what is being counted (an address, an invitation): never stored in clear. */
  keyHash(bucket: string, subject: string): string {
    return createHmac("sha256", this.#key).update(`${bucket}\n${subject}`).digest("hex");
  }

  /** Counts one attempt and says whether it may go ahead. */
  async hit(limit: Limit, subject: string): Promise<Verdict> {
    const now = this.#now();
    const windowSeconds = this.#settings.windowSeconds ?? limit.windowSeconds;
    const max = limit.max * (this.#settings.multiplier ?? 1);
    const client = await this.#pool.connect();
    try {
      await client.query("BEGIN");
      // Cleanup: rows whose window has ended are deleted before anything is counted.
      await client.query("DELETE FROM web_session.rate_limit WHERE expires_at <= $1", [now]);
      const result = await client.query<{ hits: number; expires_at: Date }>(
        `INSERT INTO web_session.rate_limit (bucket, key_hash, hits, expires_at) VALUES ($1, $2, 1, $3)
         ON CONFLICT (bucket, key_hash) DO UPDATE SET hits = web_session.rate_limit.hits + 1
         RETURNING hits, expires_at`,
        [limit.bucket, this.keyHash(limit.bucket, subject), new Date(now.getTime() + windowSeconds * 1000)],
      );
      await client.query("COMMIT");
      const row = result.rows[0];
      if (!row) {
        throw new Error("rate-limit counter was not saved");
      }
      const retryAfterSeconds = Math.max(1, Math.ceil((row.expires_at.getTime() - now.getTime()) / 1000));
      return { allowed: row.hits <= max, retryAfterSeconds };
    } catch (error) {
      await client.query("ROLLBACK").catch(() => undefined);
      throw error;
    } finally {
      client.release();
    }
  }
}

/**
 * The client's address as the boundary server set it (server.mjs). Only trusted when the request carries
 * this process's boundary token; otherwise every caller shares one strict bucket ("unknown").
 */
export function clientAddressOf(headers: Headers, env: Record<string, string | undefined> = process.env): string {
  const expected = env.FLEETOPS_BOUNDARY_TOKEN;
  const token = headers.get("x-fleetops-boundary");
  const address = headers.get("x-fleetops-client-address");
  if (!expected || !token || !address || token.length !== expected.length
    || !timingSafeEqual(Buffer.from(token), Buffer.from(expected))) {
    warnOnce();
    return "unknown";
  }
  return address;
}

let warned = false;
function warnOnce() {
  if (!warned) {
    warned = true;
    console.warn("[rate-limit] request did not come through the boundary server (server.mjs): every caller shares one bucket");
  }
}

/** The answer once a limit is reached: 429, Retry-After, and a plain message for a person. */
export function tooManyAttempts(retryAfterSeconds: number): Response {
  const minutes = Math.max(1, Math.ceil(retryAfterSeconds / 60));
  const body = `<!doctype html><html lang="en"><head><meta charset="utf-8"><title>Too many attempts - FleetOps</title></head>`
    + `<body><main><h1>Too many attempts</h1><p>Try again in ${minutes} minute${minutes === 1 ? "" : "s"}.</p></main></body></html>`;
  return new Response(body, {
    status: 429,
    headers: { "Retry-After": String(retryAfterSeconds), "Content-Type": "text/html; charset=utf-8", "Cache-Control": "no-store" },
  });
}

/** For route handlers: checks every limit for this request; returns the 429 answer, or null to go ahead. */
export async function limited(
  limiter: RateLimiter | null,
  checks: { limit: Limit; subject: string }[],
): Promise<Response | null> {
  if (!limiter) {
    // No sign-in settings, so no database: these entry points can't be protected, so they are closed.
    return new Response("Not available", { status: 503 });
  }
  let longest = 0;
  for (const check of checks) {
    const verdict = await limiter.hit(check.limit, check.subject);
    if (!verdict.allowed) {
      longest = Math.max(longest, verdict.retryAfterSeconds);
    }
  }
  return longest > 0 ? tooManyAttempts(longest) : null;
}
