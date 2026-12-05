/**
 * What an API answer means for the website (ID-2). Kept apart from fleetops-api.ts (server-only) so it
 * can be unit tested.
 *  - 401: the API refused the access token. The website does NOT send the person to sign in again: a
 *    fresh sign-in would get the same refusal (for example, a computer clock that is wrong) and loop.
 *    The page explains instead.
 *  - 403: signed in, but no FleetOps account or no access to that organization.
 */
export type ApiStatusKind = "ok" | "refused" | "no-access" | "not-found" | "unavailable";

export function kindForStatus(status: number): ApiStatusKind {
  if (status >= 200 && status < 300) return "ok";
  if (status === 401) return "refused";
  if (status === 403) return "no-access";
  if (status === 404) return "not-found";
  return "unavailable";
}
