/**
 * Server-side session store for @auth0/nextjs-auth0 (ID-2, founder decision 4 Dec 2026, ADR-0018).
 *
 * The SDK keeps only a random session ID in the browser (inside its encrypted, HttpOnly cookie) and calls
 * this store for everything else. This store:
 *  - keys rows by SHA-256(session ID), never the ID itself;
 *  - encrypts the whole session (tokens included) with AES-256-GCM, key from the environment;
 *  - enforces the approved idle and absolute limits on every read (stricter for privileged people);
 *  - implements `update` so a logout racing with a request can't bring a deleted session back;
 *  - can end one session, every session of a person, or the sessions named by a logout token;
 *  - FAILS CLOSED: if the database can't be read the person is treated as signed out.
 * It connects as `fleetops_web`, which can reach this one table and nothing else.
 */
import type { LogoutToken, SessionData, SessionDataStore } from "@auth0/nextjs-auth0/types";
import type { Pool } from "pg";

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
};

type Options = {
  pool: Pool;
  key: Buffer;
  /** The identity provider issuer this website trusts; logout tokens from others are ignored. */
  issuer: string;
  now?: () => Date;
  log?: (message: string, error?: unknown) => void;
  /** Delete expired rows on every Nth write (0 = never). */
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
  #writes = 0;

  constructor(options: Options) {
    this.#pool = options.pool;
    this.#key = options.key;
    this.#issuer = options.issuer;
    this.#now = options.now ?? (() => new Date());
    this.#log = options.log ?? ((message, error) => console.error(`[session-store] ${message}`, errorName(error)));
    this.#cleanupEvery = options.cleanupEvery ?? 100;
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

  async set(id: string, session: SessionData): Promise<void> {
    const idHash = hashSessionId(id);
    const now = this.#now();
    const createdAt = createdAtOf(session, now);
    const privileged = fleetops(session).privileged === true;
    await this.#pool.query(
      `INSERT INTO web_session.session
         (id_hash, issuer, user_sub, sid, privileged, data, created_at, updated_at, expires_at)
       VALUES ($1, $2, $3, $4, $5, $6, $7, $8, $9)
       ON CONFLICT (id_hash) DO UPDATE SET
         sid = EXCLUDED.sid, privileged = EXCLUDED.privileged, data = EXCLUDED.data,
         updated_at = EXCLUDED.updated_at, expires_at = EXCLUDED.expires_at`,
      [idHash, this.#issuer, session.user.sub, session.internal?.sid ?? null, privileged,
        encrypt(JSON.stringify(session), this.#key, idHash), createdAt, now, expiresAt(createdAt, now, privileged)],
    );
    await this.#maybeCleanup();
  }

  /** Writes only if the session still exists and hasn't expired, so a logout can't be undone. */
  async update(id: string, session: SessionData): Promise<boolean> {
    const idHash = hashSessionId(id);
    const now = this.#now();
    const privileged = fleetops(session).privileged === true;
    const result = await this.#pool.query<{ created_at: Date; updated_at: Date; privileged: boolean }>(
      "SELECT created_at, updated_at, privileged FROM web_session.session WHERE id_hash = $1",
      [idHash],
    );
    const row = result.rows[0];
    if (!row || isExpired(row.created_at, row.updated_at, row.privileged || privileged, now)) {
      if (row) {
        await this.#pool.query("DELETE FROM web_session.session WHERE id_hash = $1", [idHash]);
      }
      return false;
    }
    const updated = await this.#pool.query(
      `UPDATE web_session.session SET sid = $2, privileged = $3, data = $4, updated_at = $5, expires_at = $6
       WHERE id_hash = $1`,
      [idHash, session.internal?.sid ?? null, privileged, encrypt(JSON.stringify(session), this.#key, idHash), now,
        expiresAt(row.created_at, now, privileged)],
    );
    return (updated.rowCount ?? 0) > 0;
  }

  async delete(id: string): Promise<void> {
    try {
      await this.#pool.query("DELETE FROM web_session.session WHERE id_hash = $1", [hashSessionId(id)]);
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

  /** "Sign out everywhere": ends every session of this person. Returns how many were ended. */
  async revokeAllForUser(sub: string): Promise<number> {
    const result = await this.#pool.query("DELETE FROM web_session.session WHERE issuer = $1 AND user_sub = $2", [
      this.#issuer,
      sub,
    ]);
    return result.rowCount ?? 0;
  }

  /** Deletes rows past their limits. Also runs on its own every `cleanupEvery` writes. */
  async cleanupExpired(): Promise<number> {
    const result = await this.#pool.query("DELETE FROM web_session.session WHERE expires_at <= $1", [this.#now()]);
    return result.rowCount ?? 0;
  }

  /**
   * Runs `work` while holding a database lock for this session, so two requests never refresh the same
   * refresh token at once (rotation would treat the second use as theft). The second request waits, then
   * finds the already-refreshed tokens in the store.
   */
  async withRefreshLock<T>(sessionKey: string, work: () => Promise<T>): Promise<T> {
    const client = await this.#pool.connect();
    const lockKey = `refresh:${hashSessionId(sessionKey)}`;
    try {
      await client.query("SELECT pg_advisory_lock(hashtextextended($1, 0))", [lockKey]);
      try {
        return await work();
      } finally {
        await client.query("SELECT pg_advisory_unlock(hashtextextended($1, 0))", [lockKey]);
      }
    } finally {
      client.release();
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
