/**
 * Server-side session store for @auth0/nextjs-auth0 (ID-2, founder decision 4 Dec 2026, ADR-0018).
 *
 * The SDK keeps only a random session ID in the browser (inside its encrypted, HttpOnly cookie) and calls
 * this store for everything else. This store:
 *  - keys rows by SHA-256(session ID), never the ID itself;
 *  - encrypts the whole session (tokens included) with AES-256-GCM, key from the environment;
 *  - enforces the approved idle and absolute limits on every read (stricter for privileged people);
 *  - implements `update` so a logout racing with a request can't bring a deleted session back, and MERGES
 *    under a row lock so a late write (rolling middleware, organization switch) never puts back an older,
 *    already-rotated refresh token or an older organization choice;
 *  - serializes token refresh per session (`withRefreshLock`) on its own connections, so lock waiters can
 *    never use up the connections the refresh itself needs;
 *  - can end one session, every session of a person, or the sessions named by a logout token;
 *  - FAILS CLOSED: if the database can't be read the person is treated as signed out.
 * It connects as `fleetops_web`, which can reach this one table and nothing else.
 */
import type { LogoutToken, SessionData, SessionDataStore } from "@auth0/nextjs-auth0/types";
import { createHash } from "node:crypto";

import type { Pool, PoolClient } from "pg";

import { decrypt, encrypt, hashSessionId } from "./crypto.ts";
import { expiresAt, isExpired } from "./policy.ts";

/** What FleetOps keeps in the session next to the SDK's own data. */
export type FleetOpsSessionData = {
  /** Holds owner, admin, accounting or manager in some organization: stricter limits apply. */
  privileged?: boolean;
  /** The organization picked in this session; still checked by the API on every request. */
  organizationId?: string | null;
  /** Set when the API doesn't know this identity (no FleetOps account). */
  noAccess?: boolean;
  /** When the person last changed this data (ms). On concurrent writes the newer change wins. */
  changedAt?: number;
};

type Options = {
  pool: Pool;
  /**
   * Connections used ONLY to hold refresh locks. Separate from `pool`, so requests waiting for a lock can't
   * take every connection while the lock holder needs one to read and save the session.
   */
  lockPool: Pool;
  /** Longest wait for a refresh lock before giving up (fail closed: the person is asked to sign in). */
  lockWaitMs?: number;
  key: Buffer;
  /** The identity provider issuer this website trusts; logout tokens from others are ignored. */
  issuer: string;
  now?: () => Date;
  log?: (message: string, error?: unknown) => void;
  /** Delete expired rows after every Nth successful write, new or updated (0 = never). */
  cleanupEvery?: number;
};

type Row = { data: Buffer; privileged: boolean; created_at: Date; updated_at: Date };

export class PostgresSessionStore implements SessionDataStore {
  readonly #pool: Pool;
  readonly #key: Buffer;
  readonly #issuer: string;
  readonly #now: () => Date;
  readonly #log: (message: string, error?: unknown) => void;
  readonly #cleanupEvery: number;
  readonly #lockPool: Pool;
  readonly #lockWaitMs: number;
  readonly #lockQueues = new Map<string, Promise<void>>();
  #writes = 0;

  constructor(options: Options) {
    this.#pool = options.pool;
    this.#key = options.key;
    this.#issuer = options.issuer;
    this.#now = options.now ?? (() => new Date());
    this.#log = options.log ?? ((message, error) => console.error(`[session-store] ${message}`, errorName(error)));
    this.#cleanupEvery = options.cleanupEvery ?? 100;
    this.#lockPool = options.lockPool;
    this.#lockWaitMs = options.lockWaitMs ?? 10_000;
    if (this.#lockPool === this.#pool) {
      throw new Error("lockPool must be a separate pool from pool");
    }
  }

  async get(id: string): Promise<SessionData | null> {
    const idHash = hashSessionId(id);
    try {
      const result = await this.#pool.query<Row>(
        "SELECT data, privileged, created_at, updated_at FROM web_session.session WHERE id_hash = $1",
        [idHash],
      );
      const row = result.rows[0];
      if (!row) {
        return null;
      }
      if (isExpired(row.created_at, row.updated_at, row.privileged, this.#now())) {
        await this.#pool.query("DELETE FROM web_session.session WHERE id_hash = $1", [idHash]);
        return null;
      }
      return JSON.parse(decrypt(row.data, this.#key, idHash)) as SessionData;
    } catch (error) {
      // Fail closed: an unreadable or tampered session is no session.
      this.#log("could not read a session; treating the person as signed out", error);
      return null;
    }
  }

  /**
   * Saves a session. A new row is a sign-in: its audit event (FND-16, SEC-08: who and when only) commits
   * in the same transaction, so there is no session without its event and no event without a session.
   */
  async set(id: string, session: SessionData): Promise<void> {
    const idHash = hashSessionId(id);
    const now = this.#now();
    const createdAt = createdAtOf(session, now);
    const privileged = fleetops(session).privileged === true;
    await this.#inTransaction(async (client) => {
      const saved = await client.query<{ inserted: boolean }>(
        `INSERT INTO web_session.session
           (id_hash, issuer, user_sub, sid, privileged, data, created_at, updated_at, expires_at)
         VALUES ($1, $2, $3, $4, $5, $6, $7, $8, $9)
         ON CONFLICT (id_hash) DO UPDATE SET
           sid = EXCLUDED.sid, privileged = EXCLUDED.privileged, data = EXCLUDED.data,
           updated_at = EXCLUDED.updated_at, expires_at = EXCLUDED.expires_at
         RETURNING (xmax = 0) AS inserted`,
        [idHash, this.#issuer, session.user.sub, session.internal?.sid ?? null, privileged,
          encrypt(JSON.stringify(session), this.#key, idHash), createdAt, now, expiresAt(createdAt, now, privileged)],
      );
      if (saved.rows[0]?.inserted) {
        await client.query("SELECT web_session.record_session_event($1, $2, 'session.signed_in')", [this.#issuer, session.user.sub]);
      }
    });
    await this.#maybeCleanup();
  }

  /** Runs `work` in one database transaction on one connection. */
  async #inTransaction<T>(work: (client: PoolClient) => Promise<T>): Promise<T> {
    const client = await this.#pool.connect();
    try {
      await client.query("BEGIN");
      const result = await work(client);
      await client.query("COMMIT");
      return result;
    } catch (error) {
      await client.query("ROLLBACK").catch(() => undefined);
      throw error;
    } finally {
      client.release();
    }
  }

  /**
   * Writes only if the session still exists and hasn't expired, so a logout can't be undone. Reads the
   * stored session under a row lock and merges (see `mergeSessions`), so a writer holding an older copy
   * can't undo a newer token refresh or organization choice.
   */
  async update(id: string, session: SessionData): Promise<boolean> {
    const idHash = hashSessionId(id);
    const now = this.#now();
    const client = await this.#pool.connect();
    try {
      await client.query("BEGIN");
      const result = await client.query<Row>(
        "SELECT data, privileged, created_at, updated_at FROM web_session.session WHERE id_hash = $1 FOR UPDATE",
        [idHash],
      );
      const row = result.rows[0];
      let current: SessionData | null = null;
      if (row && !isExpired(row.created_at, row.updated_at, row.privileged || fleetops(session).privileged === true, now)) {
        try {
          current = JSON.parse(decrypt(row.data, this.#key, idHash)) as SessionData;
        } catch (error) {
          this.#log("stored session unreadable; ending it", error);
        }
      }
      if (!current) {
        if (row) {
          await client.query("DELETE FROM web_session.session WHERE id_hash = $1", [idHash]);
        }
        await client.query("COMMIT");
        return false;
      }
      const merged = mergeSessions(current, session);
      const privileged = fleetops(merged).privileged === true;
      await client.query(
        `UPDATE web_session.session SET sid = $2, privileged = $3, data = $4, updated_at = $5, expires_at = $6
         WHERE id_hash = $1`,
        [idHash, merged.internal?.sid ?? null, privileged, encrypt(JSON.stringify(merged), this.#key, idHash), now,
          expiresAt(row!.created_at, now, privileged)],
      );
      await client.query("COMMIT");
    } catch (error) {
      await client.query("ROLLBACK").catch(() => undefined);
      throw error;
    } finally {
      client.release();
    }
    await this.#maybeCleanup();
    return true;
  }

  /** Signs out: ends the session and records it (FND-16) in the same transaction. */
  async delete(id: string): Promise<void> {
    try {
      await this.#inTransaction(async (client) => {
        const ended = await client.query<{ issuer: string; user_sub: string }>(
          "DELETE FROM web_session.session WHERE id_hash = $1 RETURNING issuer, user_sub",
          [hashSessionId(id)],
        );
        const row = ended.rows[0];
        if (row) {
          await client.query("SELECT web_session.record_session_event($1, $2, 'session.signed_out')", [row.issuer, row.user_sub]);
        }
      });
    } catch (error) {
      this.#log("could not delete a session", error);
      throw error;
    }
  }

  /** Back-channel logout (Auth0 Enterprise feature; supported for when it is enabled). */
  async deleteByLogoutToken(token: LogoutToken): Promise<void> {
    if (token.iss && token.iss !== this.#issuer) {
      return;
    }
    if (token.sid) {
      await this.#pool.query("DELETE FROM web_session.session WHERE issuer = $1 AND sid = $2", [this.#issuer, token.sid]);
    } else if (token.sub) {
      await this.#pool.query("DELETE FROM web_session.session WHERE issuer = $1 AND user_sub = $2", [this.#issuer, token.sub]);
    }
  }

  /**
   * "Sign out everywhere", step 1: ends every session of this person and records it (FND-16) in one
   * transaction, then returns the refresh tokens those sessions held. Nothing outside the database runs
   * inside the transaction: the caller revokes the tokens at the identity provider afterwards, with no
   * connection held (review of PR #74), and reports the result with `recordRevocationResult`.
   */
  async revokeAllForUser(sub: string): Promise<{ ended: number; refreshTokens: string[] }> {
    return this.#inTransaction(async (client) => {
      const result = await client.query<{ id_hash: string; data: Buffer }>(
        "DELETE FROM web_session.session WHERE issuer = $1 AND user_sub = $2 RETURNING id_hash, data",
        [this.#issuer, sub],
      );
      const refreshTokens = new Set<string>();
      for (const row of result.rows) {
        try {
          const ended = JSON.parse(decrypt(row.data, this.#key, row.id_hash)) as SessionData;
          if (ended.tokenSet?.refreshToken) {
            refreshTokens.add(ended.tokenSet.refreshToken);
          }
        } catch (error) {
          this.#log("could not read an ended session's refresh token", error);
        }
      }
      const ended = result.rowCount ?? 0;
      await client.query("SELECT web_session.record_session_event($1, $2, 'session.signed_out_everywhere', $3)",
        [this.#issuer, sub, ended]);
      return { ended, refreshTokens: [...refreshTokens] };
    });
  }

  /**
   * "Sign out everywhere", step 3: records how many revocations the identity provider answered OK and
   * how many failed. The sessions are already gone (step 1), so a failure here changes nothing for the
   * person: it is logged with AUDIT_WRITE_FAILED for the operator, never thrown.
   */
  async recordRevocationResult(sub: string, revoked: number, failed: number): Promise<void> {
    try {
      await this.#pool.query("SELECT web_session.record_session_event($1, $2, 'session.token_revocation_result', NULL, $3, $4)",
        [this.#issuer, sub, revoked, failed]);
    } catch (error) {
      this.#log("AUDIT_WRITE_FAILED action=session.token_revocation_result", error);
    }
  }

  /** Deletes rows past their limits. Also runs on its own every `cleanupEvery` writes. */
  async cleanupExpired(): Promise<number> {
    // FND-17: expired rate-limit counters (keyed address hashes) go too.
    await this.#pool.query("DELETE FROM web_session.rate_limit WHERE expires_at <= $1", [this.#now()]);
    const result = await this.#pool.query("DELETE FROM web_session.session WHERE expires_at <= $1", [this.#now()]);
    return result.rowCount ?? 0;
  }

  /**
   * Runs `work` while holding a lock for this key, so two requests never refresh the same refresh token at
   * once (rotation would treat the second use as theft). The next request waits, then finds the refreshed
   * tokens in the store.
   *  1. Within this process, requests for the same key queue in memory and hold no database connection.
   *  2. Across processes, a PostgreSQL advisory lock, held on a connection from the separate `lockPool`.
   * `work` itself uses the normal pool. Waiting longer than `lockWaitMs` fails (the caller fails closed).
   */
  async withRefreshLock<T>(sessionKey: string, work: () => Promise<T>): Promise<T> {
    const lockKey = `refresh:${hashSessionId(sessionKey)}`;
    const previous = this.#lockQueues.get(lockKey) ?? Promise.resolve();
    let release!: () => void;
    const turn = previous.then(() => new Promise<void>((resolve) => (release = resolve)));
    this.#lockQueues.set(lockKey, turn);
    await previous;
    try {
      return await this.#withDatabaseLock(lockKey, work);
    } finally {
      release();
      if (this.#lockQueues.get(lockKey) === turn) {
        this.#lockQueues.delete(lockKey);
      }
    }
  }

  async #withDatabaseLock<T>(lockKey: string, work: () => Promise<T>): Promise<T> {
    const client = await this.#lockPool.connect();
    let broken = false;
    try {
      await client.query("SELECT set_config('lock_timeout', $1, false)", [`${this.#lockWaitMs}ms`]);
      await client.query("SELECT pg_advisory_lock(hashtextextended($1, 0))", [lockKey]);
      try {
        return await work();
      } finally {
        try {
          await client.query("SELECT pg_advisory_unlock(hashtextextended($1, 0))", [lockKey]);
        } catch (error) {
          // Close the connection instead of returning it: closing releases the lock.
          broken = true;
          this.#log("could not release a refresh lock; closing its connection", error);
        }
      }
    } finally {
      client.release(broken);
    }
  }

  async #maybeCleanup(): Promise<void> {
    this.#writes += 1;
    if (this.#cleanupEvery > 0 && this.#writes % this.#cleanupEvery === 0) {
      try {
        await this.cleanupExpired();
      } catch (error) {
        this.#log("expired-session cleanup failed", error);
      }
    }
  }
}

/** How many rotated-away refresh tokens a session remembers (as hashes) to recognise stale copies. */
const RETIRED_LIMIT = 50;

type TokenHistory = { retired?: string[] };

function tokenFingerprint(refreshToken: string): string {
  return createHash("sha256").update(refreshToken, "utf8").digest("hex").slice(0, 32);
}

function retiredOf(session: SessionData): string[] {
  const history = session["fleetopsTokens"] as TokenHistory | undefined;
  return Array.isArray(history?.retired) ? history.retired.filter((h) => typeof h === "string") : [];
}

/**
 * Combines the stored session with a session being written, field by field, newest wins. Runs under the
 * row lock in `update`, so the stored session is always the latest.
 *  - Tokens (and the profile that comes with them). The store remembers every refresh token that was
 *    rotated away (hashes only). A copy carrying one of those is stale and loses; a copy carrying a new,
 *    never-seen refresh token is a rotation and wins, retiring the stored one. Expiry times are whole
 *    seconds and can tie, so they decide only when the refresh token is the same.
 *  - FleetOps data (selected organization): the one changed later (`changedAt`).
 *  - Stricter limits stick: privileged if either copy says privileged.
 *  - `internal` (creation time, provider session ID) never changes after sign-in.
 */
export function mergeSessions(current: SessionData, incoming: SessionData): SessionData {
  const retired = retiredOf(current);
  const storedToken = current.tokenSet?.refreshToken;
  const writtenToken = incoming.tokenSet?.refreshToken;
  let tokens: SessionData;
  if (storedToken && writtenToken && storedToken !== writtenToken) {
    if (retired.includes(tokenFingerprint(writtenToken))) {
      tokens = current;
    } else {
      tokens = incoming;
      retired.push(tokenFingerprint(storedToken));
    }
  } else {
    tokens = (incoming.tokenSet?.expiresAt ?? 0) > (current.tokenSet?.expiresAt ?? 0) ? incoming : current;
  }
  const stored = fleetops(current);
  const writing = fleetops(incoming);
  const newer = (writing.changedAt ?? 0) > (stored.changedAt ?? 0) ? writing : stored;
  return {
    ...incoming,
    user: tokens.user,
    tokenSet: tokens.tokenSet,
    internal: current.internal,
    fleetops: { ...newer, privileged: stored.privileged === true || writing.privileged === true },
    fleetopsTokens: { retired: retired.slice(-RETIRED_LIMIT) } satisfies TokenHistory,
  };
}

export function fleetops(session: SessionData): FleetOpsSessionData {
  const value = session["fleetops"];
  return value && typeof value === "object" ? (value as FleetOpsSessionData) : {};
}

function createdAtOf(session: SessionData, fallback: Date): Date {
  const seconds = session.internal?.createdAt;
  return typeof seconds === "number" && Number.isFinite(seconds) ? new Date(seconds * 1000) : fallback;
}

/** Logs only the error's name and code: never session contents or tokens. */
function errorName(error: unknown): string {
  if (error instanceof Error) {
    const code = (error as { code?: unknown }).code;
    return code ? `${error.name} (${String(code)})` : error.name;
  }
  return error === undefined ? "" : "unknown error";
}
