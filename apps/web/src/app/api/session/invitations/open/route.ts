import { NextResponse } from "next/server";

import { clientAddressOf, limited, LIMITS } from "@/lib/rate-limit";
import { getAuth } from "@/lib/auth";
import { isSameOriginPost } from "@/lib/csrf";
import { looksLikeToken, rememberInvitation } from "@/lib/invitations";

/**
 * The accept page hands over the token from the link's fragment (ID-3b). It is kept in an HttpOnly cookie
 * for one hour and the page reloads without the fragment, so the token leaves the address bar and history.
 */
export async function POST(request: Request) {
  if (!isSameOriginPost(request)) {
    return new NextResponse("Forbidden", { status: 403 });
  }
  // FND-17 (SEC-13): each try of an invitation token counts against this address.
  const tooMany = await limited(getAuth()?.limiter ?? null, [
    { limit: LIMITS.invitation, subject: clientAddressOf(request.headers) },
  ]);
  if (tooMany) {
    return tooMany;
  }
  let token: unknown = null;
  try {
    token = ((await request.json()) as { token?: unknown }).token;
  } catch {
    token = null;
  }
  if (!looksLikeToken(token)) {
    return NextResponse.json({ ok: false }, { status: 400 });
  }
  const response = new NextResponse(null, { status: 204 });
  rememberInvitation(response, token);
  return response;
}
