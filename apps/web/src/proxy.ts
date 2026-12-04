/**
 * Next.js 16 request proxy (runs on the Node.js runtime). Handles the SDK's sign-in routes
 * (/auth/login, /auth/callback, /auth/logout, /auth/profile), keeps sessions rolling, and refreshes the
 * access token here, where the result can be saved, under a per-session lock so two requests never
 * refresh the same refresh token at once (ID-2, identity plan 10.2).
 */
import { NextResponse, type NextRequest } from "next/server";

import { accessTokenFor, getAuth } from "@/lib/auth";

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
  // Refreshes (under the lock) when the token is close to expiry; the result is saved on this response.
  try {
    await accessTokenFor(auth, request, response);
  } catch {
    // Session store down: the page then sees no session and asks for sign-in (fail closed).
  }
  return response;
}

export const config = {
  matcher: ["/((?!_next/static|_next/image|favicon.ico|robots.txt).*)"],
};
