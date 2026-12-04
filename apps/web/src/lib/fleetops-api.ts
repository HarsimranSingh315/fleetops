import "server-only";

/**
 * Calls the FleetOps API as the signed-in person (ID-2). Runs only on the server: the access token comes
 * from the server-side session and is sent server-to-server; the browser never sees it. The selected
 * organization goes in the organization header, which the API treats as untrusted and re-checks (CR-28).
 */
import { apiBaseUrl } from "./api";
import { accessTokenFor, fleetopsOf, getAuth } from "./auth";

export class NotSignedIn extends Error {}

export type ApiResult<T> =
  | { kind: "ok"; data: T }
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
    if (response.status === 401) throw new NotSignedIn();
    if (response.status === 403) return { kind: "no-access" };
    if (response.status === 404) return { kind: "not-found" };
    if (!response.ok) return { kind: "unavailable" };
    return { kind: "ok", data: (await response.json()) as T };
  } catch (error) {
    if (error instanceof NotSignedIn) throw error;
    return { kind: "unavailable" };
  }
}

export type Me = {
  userId: string;
  displayName: string;
  email: string;
  selectedOrganizationId: string | null;
  memberships: { organizationId: string; organizationName: string; organizationSlug: string; roles: string[] }[];
};
