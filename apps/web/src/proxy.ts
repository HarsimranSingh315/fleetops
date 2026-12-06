import { NextResponse, type NextRequest } from "next/server";

import { accessTokenFor, getAuth } from "@/lib/auth";
import { clientAddressOf, LIMITS, tooManyAttempts } from "@/lib/rate-limit";
import { contentSecurityPolicy, headerOptionsFromEnv, newNonce, staticSecurityHeaders } from "@/lib/security-headers";

/**
 * Runs before every page and route (not static files):
 *  - FND-17 (SEC-13): limits starting sign-in and the sign-in callback per client address;
 *  - FND-17 (SEC-14): a fresh nonce and a strict Content Security Policy, given to Next.js on the request
 *    (it puts the nonce on its own scripts) and sent to the browser on the response, with the other
 *    security headers;
 *  - ID-2: the Auth0 routes and session refresh.
 */
export async function proxy(request: NextRequest) {
  const options = headerOptionsFromEnv();
  const nonce = newNonce();
  const auth = getAuth();
  const identityOrigin = auth ? new URL(auth.issuer).origin : null;
  const csp = contentSecurityPolicy(nonce, identityOrigin, options);
  const secure = (response: Response) => {
    for (const [name, value] of Object.entries(staticSecurityHeaders(options))) {
      response.headers.set(name, value);
    }
    if (request.nextUrl.pathname.startsWith("/invitations/")) {
      response.headers.set("Referrer-Policy", "same-origin"); // ID-3b (see next.config.ts)
    }
    response.headers.set("Content-Security-Policy", csp);
    return response;
  };

  const path = request.nextUrl.pathname;
  const isAuthRoute = path.startsWith("/auth/");
  if (!auth) {
    return secure(isAuthRoute ? new NextResponse("Sign-in is not configured.", { status: 503 }) : withNonce(request, csp));
  }

  const limit = path === "/auth/login" ? LIMITS.signInStart : path === "/auth/callback" ? LIMITS.signInCallback : null;
  if (limit) {
    try {
      const verdict = await auth.limiter.hit(limit, clientAddressOf(request.headers));
      if (!verdict.allowed) {
        return secure(tooManyAttempts(verdict.retryAfterSeconds));
      }
    } catch {
      // Counters unavailable: sign-in can't be protected, so it waits (fail closed).
      return secure(new NextResponse("Sign-in is unavailable. Try again in a moment.", { status: 503 }));
    }
  }

  const authResponse = await auth.client.middleware(request);
  if (isAuthRoute || authResponse.headers.has("location")) {
    return secure(authResponse);
  }
  // Pages: the nonce must reach Next.js on the request; keep everything the Auth0 middleware set
  // (rolling-session cookies, headers) on the response.
  const response = withNonce(request, csp);
  for (const cookie of authResponse.cookies.getAll()) {
    response.cookies.set(cookie);
  }
  authResponse.headers.forEach((value, name) => {
    const key = name.toLowerCase();
    if (!key.startsWith("x-middleware-") && key !== "set-cookie") {
      response.headers.set(name, value);
    }
  });
  // Refreshes (under the lock) when the token is close to expiry; the result is saved on this response.
  try {
    await accessTokenFor(auth, request, response);
  } catch {
    // Session store down: the page then sees no session and asks for sign-in (fail closed).
  }
  return secure(response);
}

function withNonce(request: NextRequest, csp: string): NextResponse {
  const headers = new Headers(request.headers);
  headers.set("Content-Security-Policy", csp);
  return NextResponse.next({ request: { headers } });
}

export const config = {
  matcher: ["/((?!_next/static|_next/image|favicon.ico|robots.txt).*)"],
};
