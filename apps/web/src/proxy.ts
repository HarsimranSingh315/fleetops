/**
 * Next.js 16 request proxy (runs on the Node.js runtime). Handles the SDK's sign-in routes
 * (/auth/login, /auth/callback, /auth/logout, /auth/profile), keeps sessions rolling, and refreshes the
 * access token here, where the result can be saved, under a per-session lock so two requests never
 * refresh the same refresh token at once (ID-2, identity plan 10.2).
 */
import { NextResponse, type NextRequest } from "next/server";

import { getAuth } from "@/lib/auth";

const REFRESH_WHEN_LESS_THAN_SECONDS = 60;

export async function proxy(request: NextRequest) {
  const auth = getAuth();
  const isAuthRoute = request.nextUrl.pathname.startsWith("/auth/");
  if (!auth) {
    return isAuthRoute ? new NextResponse("Sign-in is not configured.", { status: 503 }) : NextResponse.next();
  }
  const response = await auth.client.middleware(request);
  if (isAuthRoute) {
    return response;
  }
  const session = await auth.client.getSession(request);
  const expiresAt = session?.tokenSet.expiresAt ?? 0;
  if (session && expiresAt - Date.now() / 1000 < REFRESH_WHEN_LESS_THAN_SECONDS) {
    try {
      await auth.store.withRefreshLock(session.internal.sid, () => auth.client.getAccessToken(request, response));
    } catch {
      // Refresh failed or the session store is down: the page sees no usable token and asks for sign-in.
    }
  }
  return response;
}

export const config = {
  matcher: ["/((?!_next/static|_next/image|favicon.ico|robots.txt).*)"],
};
