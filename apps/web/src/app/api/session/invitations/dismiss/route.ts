import { NextResponse } from "next/server";

import { isSameOriginPost } from "@/lib/csrf";
import { forgetInvitation } from "@/lib/invitations";

/** Forget a pending invitation on this browser (ID-3b). The invitation itself stays as it is. */
export async function POST(request: Request) {
  if (!isSameOriginPost(request)) {
    return new NextResponse("Forbidden", { status: 403 });
  }
  const response = NextResponse.redirect(new URL("/account", process.env.APP_BASE_URL), 303);
  forgetInvitation(response);
  return response;
}
