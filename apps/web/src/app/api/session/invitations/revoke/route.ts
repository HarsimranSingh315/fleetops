import { NextResponse } from "next/server";

import { isSameOriginPost } from "@/lib/csrf";
import { apiAction, NotSignedIn } from "@/lib/fleetops-api";

const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;

/** Revoke an open invitation of the selected organization (ID-3b). */
export async function POST(request: Request) {
  if (!isSameOriginPost(request)) {
    return new NextResponse("Forbidden", { status: 403 });
  }
  const id = String((await request.formData()).get("invitationId") ?? "");
  const back = (query: string) => NextResponse.redirect(new URL(`/account?${query}`, process.env.APP_BASE_URL), 303);
  if (!UUID.test(id)) {
    return back("inviteError=invalid-request");
  }
  try {
    const result = await apiAction(`/api/v1/invitations/${id}`, { method: "DELETE" });
    return result.ok ? back("revoked=1") : back(`inviteError=${encodeURIComponent(result.code)}`);
  } catch (error) {
    if (error instanceof NotSignedIn) {
      return NextResponse.redirect(new URL("/auth/login?returnTo=/account", process.env.APP_BASE_URL), 303);
    }
    throw error;
  }
}
