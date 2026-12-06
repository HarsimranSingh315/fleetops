import "server-only";

/**
 * Calls the FleetOps API as the signed-in person (ID-2). Runs only on the server: the access token comes
 * from the server-side session and is sent server-to-server; the browser never sees it. The selected
 * organization goes in the organization header, which the API treats as untrusted and re-checks (CR-28).
 */
import { apiBaseUrl } from "./api";
import { kindForStatus } from "./api-status.ts";
import { accessTokenFor, fleetopsOf, getAuth } from "./auth";

export class NotSignedIn extends Error {}

export type ApiResult<T> =
  | { kind: "ok"; data: T }
  | { kind: "refused" }
  | { kind: "no-access" }
  | { kind: "not-found" }
  | { kind: "unavailable" };

export async function callApi<T>(path: string, options: { organizationId?: string | null } = {}): Promise<ApiResult<T>> {
  const auth = getAuth();
  const session = auth ? await auth.client.getSession() : null;
  if (!auth || !session) {
    throw new NotSignedIn();
  }
  // Never auth.client.getAccessToken() directly: that could refresh outside the refresh lock.
  let token: string | null;
  try {
    token = await accessTokenFor(auth);
  } catch {
    token = null;
  }
  if (!token) {
    throw new NotSignedIn();
  }
  const headers: Record<string, string> = { Authorization: `Bearer ${token}` };
  const organizationId = options.organizationId === undefined ? fleetopsOf(session).organizationId : options.organizationId;
  if (organizationId) {
    headers["FleetOps-Organization"] = organizationId;
  }
  try {
    const response = await fetch(`${apiBaseUrl()}${path}`, { headers, cache: "no-store", signal: AbortSignal.timeout(5000) });
    const kind = kindForStatus(response.status);
    if (kind !== "ok") return { kind };
    return { kind: "ok", data: (await response.json()) as T };
  } catch {
    return { kind: "unavailable" };
  }
}

export type Me = {
  userId: string;
  displayName: string;
  email: string;
  selectedOrganizationId: string | null;
  /** organizationStatus: "active", or "suspended" = sign-in and read only (PLT-05, FND-14). */
  memberships: {
    organizationId: string;
    organizationName: string;
    organizationSlug: string;
    roles: string[];
    organizationStatus: string;
  }[];
};

export type ApiAction<T> = { ok: true; status: number; data: T | null } | { ok: false; status: number; code: string };

/**
 * A call through the API as the signed-in person (ID-3b): POST/PATCH/DELETE with a JSON body, or a GET whose
 * refusal code the page needs (WF-02 availability). Keeps the
 * API's problem `code`, so pages can explain a refusal. Throws NotSignedIn like callApi.
 */
export async function apiAction<T>(
  path: string,
  options: { method: "GET" | "POST" | "PATCH" | "DELETE"; body?: unknown; organizationId?: string | null; idempotencyKey?: string },
): Promise<ApiAction<T>> {
  const auth = getAuth();
  const session = auth ? await auth.client.getSession() : null;
  if (!auth || !session) {
    throw new NotSignedIn();
  }
  let token: string | null;
  try {
    token = await accessTokenFor(auth);
  } catch {
    token = null;
  }
  if (!token) {
    throw new NotSignedIn();
  }
  const headers: Record<string, string> = { Authorization: `Bearer ${token}` };
  const organizationId = options.organizationId === undefined ? fleetopsOf(session).organizationId : options.organizationId;
  if (organizationId) {
    headers["FleetOps-Organization"] = organizationId;
  }
  if (options.idempotencyKey) {
    headers["Idempotency-Key"] = options.idempotencyKey;
  }
  return send<T>(path, options.method, headers, options.body);
}

/**
 * The two API calls that need no sign-in, only an invitation token (ID-3b): looking at an invitation and
 * setting up a login. The token travels in the body, never in a URL.
 */
export async function invitationTokenAction<T>(action: "lookup" | "login-setup", token: string): Promise<ApiAction<T>> {
  return send<T>(`/api/v1/invitations/${action}`, "POST", {}, { token });
}

async function send<T>(path: string, method: string, headers: Record<string, string>, body?: unknown): Promise<ApiAction<T>> {
  try {
    const response = await fetch(`${apiBaseUrl()}${path}`, {
      method,
      headers: body === undefined ? headers : { ...headers, "Content-Type": "application/json" },
      body: body === undefined ? undefined : JSON.stringify(body),
      cache: "no-store",
      signal: AbortSignal.timeout(15000),
    });
    const text = await response.text();
    let json: unknown = null;
    try {
      json = text ? JSON.parse(text) : null;
    } catch {
      json = null;
    }
    if (response.ok) {
      return { ok: true, status: response.status, data: json as T | null };
    }
    const code = typeof (json as { code?: unknown } | null)?.code === "string" ? (json as { code: string }).code : `http-${response.status}`;
    return { ok: false, status: response.status, code };
  } catch {
    return { ok: false, status: 503, code: "unavailable" };
  }
}
