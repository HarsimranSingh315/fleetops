import { NextResponse } from "next/server";

import { getAuth } from "@/lib/auth";
import { isSameOriginPost } from "@/lib/csrf";

/**
 * Ends every FleetOps session of this person on every device (stolen-session response), then signs out
 * of Auth0 here. Tokens of the other sessions lived only in the deleted rows, so they are gone too.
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
  await auth.store.revokeAllForUser(session.user.sub);
  return NextResponse.redirect(new URL("/auth/logout", process.env.APP_BASE_URL), 303);
}
