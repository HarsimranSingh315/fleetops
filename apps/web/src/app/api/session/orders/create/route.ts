import { NextResponse } from "next/server";

import { isSameOriginPost } from "@/lib/csrf";
import { orderFromForm } from "@/lib/dispatch";
import { apiAction, NotSignedIn } from "@/lib/fleetops-api";

const UUID_V4 = /^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/;

/**
 * Save a new order with its load and stops (WF-01, #81): one call to the API's one command. The form's
 * idempotency key goes with it (CR-14), so sending the same form twice creates one order and one load.
 * The API decides who may create and checks every field again.
 */
export async function POST(request: Request) {
  if (!isSameOriginPost(request)) {
    return new NextResponse("Forbidden", { status: 403 });
  }
  const form = await request.formData();
  const idempotencyKey = String(form.get("idempotencyKey") ?? "").toLowerCase();
  const fields = {
    reference: String(form.get("reference") ?? ""),
    pickup: String(form.get("pickup") ?? ""),
    delivery: String(form.get("delivery") ?? ""),
  };
  // Only a fixed error code goes in the URL, never what was typed (URLs end up in logs). The form comes
  // back with a fresh key, so a corrected order is a new request.
  const back = (code: string) =>
    NextResponse.redirect(new URL(`/dispatch/new?error=${encodeURIComponent(code)}`, process.env.APP_BASE_URL), 303);
  const checked = orderFromForm(fields);
  if (!checked.ok) {
    return back(checked.code);
  }
  if (!UUID_V4.test(idempotencyKey)) {
    return back("invalid-request");
  }
  try {
    const result = await apiAction("/api/v1/orders", { method: "POST", body: checked.body, idempotencyKey });
    if (!result.ok) {
      return back(result.code);
    }
    return NextResponse.redirect(new URL("/dispatch?created=1", process.env.APP_BASE_URL), 303);
  } catch (error) {
    if (error instanceof NotSignedIn) {
      return NextResponse.redirect(new URL("/auth/login?returnTo=/dispatch/new", process.env.APP_BASE_URL), 303);
    }
    throw error;
  }
}
