import "server-only";

import { cache } from "react";

import { callApi, type Me } from "./fleetops-api";

/**
 * The signed-in person and their organizations, fetched once per request: the app shell and the page
 * under it share the answer instead of asking the API twice. Throws NotSignedIn like callApi.
 */
export const getMe = cache(() => callApi<Me>("/api/v1/me", { organizationId: null }));
