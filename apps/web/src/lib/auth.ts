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
import pg from "pg";

import { apiBaseUrl } from "./api";
import { parseKey } from "./session/crypto.ts";
import { isPrivileged, STANDARD_LIMITS } from "./session/policy.ts";
import { fleetops, PostgresSessionStore, type FleetOpsSessionData } from "./session/postgres-store.ts";

export type Auth = { client: Auth0Client; store: PostgresSessionStore };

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
  const store = new PostgresSessionStore({ pool, key: parseKey(process.env.WEB_SESSION_ENCRYPTION_KEY), issuer });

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
    // Tokens never leave the server: no endpoint hands them to the browser.
    enableAccessTokenEndpoint: false,
    signInReturnToPath: "/account",
    beforeSessionSaved: async (session) => enrich(session),
  });
  return { client, store };
}

/**
 * Before a session is saved (sign-in and token refresh): keep only standard profile claims, and ask the
 * FleetOps API who this person is, so the stricter limits apply to anyone holding a privileged role.
 * If the API can't be asked, the stricter limits apply (fail closed).
 */
async function enrich(session: SessionData): Promise<SessionData> {
  const previous = fleetops(session);
  const next: FleetOpsSessionData = { organizationId: previous.organizationId ?? null };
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
