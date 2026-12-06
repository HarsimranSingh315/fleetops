import { NextResponse } from "next/server";

import { isSameOriginPost } from "@/lib/csrf";
import { apiAction, NotSignedIn } from "@/lib/fleetops-api";

const ROLES = new Set(["owner", "admin", "manager", "dispatcher", "support", "accounting"]);
const UUID_V4 = /^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/;

/**
 * Invite someone into the selected organization (ID-3b, PLT-04). The API checks who may grant what. The
 * form's idempotency key goes with it (FND-11): sending the same form again gives the same invitation.
 */
export async function POST(request: Request) {
  if (!isSameOriginPost(request)) {
    return new NextResponse("Forbidden", { status: 403 });
  }
  const form = await request.formData();
  const email = String(form.get("email") ?? "").trim();
  const role = String(form.get("role") ?? "");
  // FND-11 (CR-14): the key the form was shown with; the same form sent twice is one invitation.
  const idempotencyKey = String(form.get("idempotencyKey") ?? "").toLowerCase();
  const back = (query: string) => NextResponse.redirect(new URL(`/account?${query}`, process.env.APP_BASE_URL), 303);
  if (!email || email.length > 320 || !ROLES.has(role) || !UUID_V4.test(idempotencyKey)) {
    return back("inviteError=invalid-request");
  }
  try {
    const result = await apiAction("/api/v1/invitations", { method: "POST", body: { email, roles: [role] }, idempotencyKey });
    return result.ok ? back("invited=1") : back(`inviteError=${encodeURIComponent(result.code)}`);
  } catch (error) {
    if (error instanceof NotSignedIn) {
      return NextResponse.redirect(new URL("/auth/login?returnTo=/account", process.env.APP_BASE_URL), 303);
    }
    throw error;
  }
}
