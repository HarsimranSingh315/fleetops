import "server-only";

/**
 * Sign-in for the website (ID-2, ADR-0005, ADR-0018). Auth0 signs people in; this module wires the
 * official SDK to FleetOps' server-side PostgreSQL session store and the approved session policy.
 *
 * When the Auth0 settings or the session store settings are missing, sign-in is simply "not configured":
 * the status page keeps working and every sign-in route answers 503. Nothing falls back to a weaker mode.
 */
import { Auth0Client, filterDefaultIdTokenClaims } from "@auth0/nextjs-auth0/server";
import type { SessionData } from "@auth0/nextjs-auth0/types";
import type { NextRequest, NextResponse } from "next/server";
import pg from "pg";

import { apiBaseUrl } from "./api";
import { limiterSettingsFromEnv, RateLimiter } from "./rate-limit.ts";
import { parseKey } from "./session/crypto.ts";
import { isPrivileged, STANDARD_LIMITS } from "./session/policy.ts";
import { fleetops, PostgresSessionStore, type FleetOpsSessionData } from "./session/postgres-store.ts";

/** limiter: FND-17 rate limits on the sign-in and invitation entry points (same database pool). */
export type Auth = { client: Auth0Client; store: PostgresSessionStore; issuer: string; limiter: RateLimiter };

/** Refresh the access token when it has less than this left (SDK and FleetOps use the same margin). */
export const REFRESH_MARGIN_SECONDS = 60;

const REQUIRED = [
  "AUTH0_DOMAIN",
  "AUTH0_CLIENT_ID",
  "AUTH0_CLIENT_SECRET",
  "AUTH0_SECRET",
  "AUTH0_AUDIENCE",
  "APP_BASE_URL",
  "WEB_SESSION_ENCRYPTION_KEY",
] as const;

type Cached = { auth: Auth | null };
const globalCache = globalThis as unknown as { __fleetopsAuth?: Cached };

/** The configured sign-in, or null when this environment has no sign-in settings. */
export function getAuth(): Auth | null {
  if (!globalCache.__fleetopsAuth) {
    globalCache.__fleetopsAuth = { auth: build() };
  }
  return globalCache.__fleetopsAuth.auth;
}

export function sessionDatabaseUrl(): string | null {
  if (process.env.WEB_SESSION_DATABASE_URL) {
    return process.env.WEB_SESSION_DATABASE_URL;
  }
  const password = process.env.FLEETOPS_WEB_DB_PASSWORD;
  if (!password) {
    return null;
  }
  const host = process.env.WEB_SESSION_DB_HOST ?? "localhost";
  const port = process.env.WEB_SESSION_DB_PORT ?? "5432";
  const name = process.env.WEB_SESSION_DB_NAME ?? "fleetops";
  return `postgres://fleetops_web:${encodeURIComponent(password)}@${host}:${port}/${name}`;
}

function build(): Auth | null {
  const missing = REQUIRED.filter((name) => !process.env[name]);
  const databaseUrl = sessionDatabaseUrl();
  if (missing.length > 0 || !databaseUrl) {
    if (process.env.NODE_ENV === "production" && process.env.FLEETOPS_ENVIRONMENT && ["staging", "production"].includes(process.env.FLEETOPS_ENVIRONMENT)) {
      throw new Error(`Sign-in settings missing in ${process.env.FLEETOPS_ENVIRONMENT}: ${[...missing, ...(databaseUrl ? [] : ["FLEETOPS_WEB_DB_PASSWORD"])].join(", ")}`);
    }
    return null;
  }
  const domain = process.env.AUTH0_DOMAIN as string;
  const issuer = `https://${domain}/`;
  const pool = new pg.Pool({ connectionString: databaseUrl, max: 5, connectionTimeoutMillis: 3000, idleTimeoutMillis: 30_000 });
  // Refresh locks only (ADR-0018): kept apart so lock waiters never starve the session reads and writes.
  const lockPool = new pg.Pool({ connectionString: databaseUrl, max: 3, connectionTimeoutMillis: 10_000, idleTimeoutMillis: 30_000 });
  const sessionKey = parseKey(process.env.WEB_SESSION_ENCRYPTION_KEY);
  const store = new PostgresSessionStore({ pool, lockPool, key: sessionKey, issuer });
  const limiter = new RateLimiter({ pool, sessionKey, settings: limiterSettingsFromEnv() });

  const client = new Auth0Client({
    domain,
    clientId: process.env.AUTH0_CLIENT_ID,
    clientSecret: process.env.AUTH0_CLIENT_SECRET,
    secret: process.env.AUTH0_SECRET,
    appBaseUrl: process.env.APP_BASE_URL,
    authorizationParameters: {
      audience: process.env.AUTH0_AUDIENCE,
      scope: "openid profile email offline_access",
      // Every sign-in asks for the password, so an Auth0 session left over after FleetOps ended its own
      // session can't sign the person back in silently (identity plan 10.1).
      prompt: "login",
    },
    session: {
      rolling: true,
      inactivityDuration: STANDARD_LIMITS.idleMs / 1000,
      absoluteDuration: STANDARD_LIMITS.absoluteMs / 1000,
      cookie: { name: "__fleetops_session", sameSite: "lax", secure: true },
    },
    sessionStore: store,
    // Tokens never leave the server: no endpoint hands them to the browser, and the logout redirect
    // carries no ID token (the SDK adds client_id instead).
    enableAccessTokenEndpoint: false,
    includeIdTokenHintInOIDCLogoutUrl: false,
    tokenRefreshBuffer: REFRESH_MARGIN_SECONDS,
    signInReturnToPath: "/account",
    beforeSessionSaved: async (session) => enrich(session),
  });
  return { client, store, issuer, limiter };
}

function needsRefresh(session: SessionData): boolean {
  return (session.tokenSet.expiresAt ?? 0) - Date.now() / 1000 < REFRESH_MARGIN_SECONDS;
}

/**
 * THE way to get the signed-in person's access token on the server (proxy, pages, route handlers).
 * Refreshing happens only here, under the per-session refresh lock, and re-checks after the lock: a request
 * that waited finds the tokens the first one already refreshed and does not refresh again. Returns null
 * when the person is not signed in or the token can't be refreshed (callers then ask for sign-in).
 * Pass request and response from the proxy, where the refreshed session can always be saved.
 */
export async function accessTokenFor(auth: Auth, request?: NextRequest, response?: NextResponse): Promise<string | null> {
  const read = () => (request ? auth.client.getSession(request) : auth.client.getSession());
  let session = await read();
  if (!session) {
    return null;
  }
  if (needsRefresh(session)) {
    const lockKey = `${session.user.sub}|${session.internal?.sid ?? ""}`;
    try {
      await auth.store.withRefreshLock(lockKey, async () => {
        const latest = await read();
        if (latest && needsRefresh(latest)) {
          if (request && response) {
            await auth.client.getAccessToken(request, response, { refresh: true });
          } else {
            await auth.client.getAccessToken({ refresh: true });
          }
        }
      });
    } catch {
      // Refresh refused or the lock timed out: fall through; an expired token below means "sign in again".
    }
    session = await read();
  }
  if (!session?.tokenSet.accessToken || (session.tokenSet.expiresAt ?? 0) <= Date.now() / 1000) {
    return null;
  }
  return session.tokenSet.accessToken;
}

/**
 * Revokes refresh tokens at the identity provider (RFC 7009), e.g. after "sign out on every device".
 * Best effort, like the SDK's own logout: a failure is logged (never the token) and sign-out still happens.
 */
export async function revokeRefreshTokens(auth: Auth, refreshTokens: string[]): Promise<{ revoked: number; failed: number }> {
  let revoked = 0;
  let failed = 0;
  if (refreshTokens.length === 0) {
    return { revoked, failed };
  }
  let endpoint: string | undefined;
  try {
    const discovery = await fetch(`${auth.issuer}.well-known/openid-configuration`, { cache: "no-store", signal: AbortSignal.timeout(5000) });
    endpoint = ((await discovery.json()) as { revocation_endpoint?: string }).revocation_endpoint;
  } catch {
    endpoint = undefined;
  }
  for (const token of refreshTokens) {
    try {
      if (!endpoint) throw new Error("no revocation endpoint");
      const response = await fetch(endpoint, {
        method: "POST",
        headers: { "content-type": "application/x-www-form-urlencoded" },
        body: new URLSearchParams({
          token,
          token_type_hint: "refresh_token",
          client_id: process.env.AUTH0_CLIENT_ID as string,
          client_secret: process.env.AUTH0_CLIENT_SECRET as string,
        }),
        cache: "no-store",
        signal: AbortSignal.timeout(5000),
      });
      if (!response.ok) throw new Error(`revocation answered ${response.status}`);
      revoked += 1;
    } catch (error) {
      failed += 1;
      console.error("[sign-out-everywhere] could not revoke a refresh token:", error instanceof Error ? error.message : "unknown error");
    }
  }
  return { revoked, failed };
}

/**
 * Before a session is saved (sign-in and token refresh): keep only standard profile claims, and ask the
 * FleetOps API who this person is, so the stricter limits apply to anyone holding a privileged role.
 * If the API can't be asked, the stricter limits apply (fail closed).
 */
async function enrich(session: SessionData): Promise<SessionData> {
  const previous = fleetops(session);
  // Keeps `changedAt`: a refresh must not count as a newer organization choice (see mergeSessions).
  const next: FleetOpsSessionData = { organizationId: previous.organizationId ?? null, changedAt: previous.changedAt };
  try {
    const response = await fetch(`${apiBaseUrl()}/api/v1/me`, {
      headers: { Authorization: `Bearer ${session.tokenSet.accessToken}` },
      cache: "no-store",
      signal: AbortSignal.timeout(3000),
    });
    if (response.status === 403) {
      next.noAccess = true;
      next.privileged = false;
      next.organizationId = null;
    } else if (response.ok) {
      const me = (await response.json()) as { memberships?: { roles?: string[] }[] };
      next.privileged = previous.privileged === true || (me.memberships ?? []).some((m) => isPrivileged(m.roles ?? []));
    } else {
      next.privileged = true;
    }
  } catch {
    next.privileged = true;
  }
  return { ...session, user: filterDefaultIdTokenClaims(session.user), fleetops: next };
}

/** The current person's FleetOps data in the session (selected organization, limits, access). */
export function fleetopsOf(session: SessionData): FleetOpsSessionData {
  return fleetops(session);
}
