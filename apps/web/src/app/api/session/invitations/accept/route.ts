import { NextResponse } from "next/server";

import { apiAction, callApi, NotSignedIn, type Me } from "@/lib/fleetops-api";
import { clientAddressOf, limited, LIMITS } from "@/lib/rate-limit";
import { fleetopsOf, getAuth } from "@/lib/auth";
import { forgetInvitation, pendingInvitationToken } from "@/lib/invitations";
import { isPrivileged } from "@/lib/session/policy.ts";
import { isSameOriginPost } from "@/lib/csrf";

/**
 * Accept the pending invitation as the signed-in person (ID-3b, PLT-04). The API checks that their
 * verified email matches; on success the new organization is selected and the cookie cleared.
 */
export async function POST(request: Request) {
  if (!isSameOriginPost(request)) {
    return new NextResponse("Forbidden", { status: 403 });
  }
  // FND-17 (SEC-13): accepting counts against this address like opening an invitation.
  const tooMany = await limited(getAuth()?.limiter ?? null, [
    { limit: LIMITS.invitation, subject: clientAddressOf(request.headers) },
  ]);
  if (tooMany) {
    return tooMany;
  }
  const auth = getAuth();
  const session = auth ? await auth.client.getSession() : null;
  if (!auth || !session) {
    return NextResponse.redirect(new URL("/auth/login?returnTo=/invitations/accept", process.env.APP_BASE_URL), 303);
  }
  const token = await pendingInvitationToken();
  const back = (query: string) =>
    NextResponse.redirect(new URL(`/invitations/accept?${query}`, process.env.APP_BASE_URL), 303);
  if (!token) {
    return back("error=invitation-not-valid");
  }
  try {
    const result = await apiAction<{ organizationId: string }>("/api/v1/invitations/accept", {
      method: "POST",
      body: { token },
      organizationId: null,
    });
    if (!result.ok || !result.data) {
      return back(`error=${encodeURIComponent(result.ok ? "unavailable" : result.code)}`);
    }
    const organizationId = result.data.organizationId;
    const me = await callApi<Me>("/api/v1/me", { organizationId: null });
    const privileged =
      fleetopsOf(session).privileged === true || me.kind !== "ok" || me.data.memberships.some((m) => isPrivileged(m.roles));
    await auth.client.updateSession({
      ...session,
      fleetops: { ...fleetopsOf(session), organizationId, privileged, noAccess: false, changedAt: Date.now() },
    });
    const response = NextResponse.redirect(new URL("/account?joined=1", process.env.APP_BASE_URL), 303);
    forgetInvitation(response);
    return response;
  } catch (error) {
    if (error instanceof NotSignedIn) {
      return NextResponse.redirect(new URL("/auth/login?returnTo=/invitations/accept", process.env.APP_BASE_URL), 303);
    }
    throw error;
  }
}
