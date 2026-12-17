import { NextResponse } from "next/server";

import { fleetopsOf, getAuth } from "@/lib/auth";
import { isSameOriginPost } from "@/lib/csrf";
import { callApi, NotSignedIn, type Me } from "@/lib/fleetops-api";
import { landingAfterSwitch } from "@/lib/navigation";
import { isPrivileged } from "@/lib/session/policy.ts";

/** Where the switch may send the person back to: fixed paths only, never a URL from the form (open redirect). */
const RETURN_PATHS = new Set(["/account", "/dispatch", "/work"]);

const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;

/**
 * Switches the organization for this session (PLT-02). The API decides: the choice is kept only if
 * the API accepts it with the person's own token (active membership, organization not closed).
 * CSRF-protected; never trusts the form value on its own.
 */
export async function POST(request: Request) {
  if (!isSameOriginPost(request)) {
    return new NextResponse("Forbidden", { status: 403 });
  }
  const auth = getAuth();
  const session = auth ? await auth.client.getSession() : null;
  if (!auth || !session) {
    return new NextResponse("Sign in first", { status: 401 });
  }
  const form = await request.formData();
  const organizationId = String(form.get("organizationId") ?? "");
  const requested = String(form.get("returnTo") ?? "");
  let returnTo = RETURN_PATHS.has(requested) ? requested : "/account";
  const back = (error?: string) =>
    NextResponse.redirect(new URL(error ? `/account?error=${error}` : returnTo, process.env.APP_BASE_URL), 303);
  if (!UUID.test(organizationId)) {
    return back("organization");
  }
  try {
    const check = await callApi<Me>("/api/v1/me", { organizationId });
    if (check.kind !== "ok" || check.data.selectedOrganizationId !== organizationId) {
      return back("organization");
    }
    // PB-01: never land on a page the new membership cannot open (e.g. a driver sent to the dispatch board).
    const chosen = check.data.memberships.find((m) => m.organizationId === organizationId);
    returnTo = landingAfterSwitch(returnTo, chosen?.permissions ?? []);
    const all = await callApi<Me>("/api/v1/me", { organizationId: null });
    const privileged =
      fleetopsOf(session).privileged === true ||
      all.kind !== "ok" ||
      all.data.memberships.some((m) => isPrivileged(m.roles));
    // changedAt makes this choice win over any older copy written at the same time (mergeSessions). The
    // store keeps the newest tokens, so this snapshot can't put back a refresh token that was rotated.
    await auth.client.updateSession({
      ...session,
      fleetops: { ...fleetopsOf(session), organizationId, privileged, changedAt: Date.now() },
    });
  } catch (error) {
    if (error instanceof NotSignedIn) {
      return NextResponse.redirect(new URL("/auth/login?returnTo=/account", process.env.APP_BASE_URL), 303);
    }
    throw error;
  }
  return back();
}
