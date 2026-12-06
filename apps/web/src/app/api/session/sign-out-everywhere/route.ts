import { NextResponse } from "next/server";

import { getAuth, revokeRefreshTokens } from "@/lib/auth";
import { isSameOriginPost } from "@/lib/csrf";
import { signOutEverywhere } from "@/lib/sign-out-everywhere";

/**
 * Ends every FleetOps session of this person on every device (stolen-session response): deletes the
 * sessions, revokes at Auth0 the refresh token each of them held (founder decision, 4 Dec 2026), then
 * signs out of Auth0 here. Refresh tokens Auth0 gave to other applications are not touched. The audit
 * log records the sessions ended, then the revocations Auth0 answered OK or failed (FND-16, SEC-08).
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
  // Sessions end and are audited first (committed); Auth0 is called after, with no database connection held.
  await signOutEverywhere(auth.store, session.user.sub, (refreshTokens) => revokeRefreshTokens(auth, refreshTokens));
  return NextResponse.redirect(new URL("/auth/logout", process.env.APP_BASE_URL), 303);
}
