import { NextResponse } from "next/server";

import { isSameOriginPost } from "@/lib/csrf";
import { apiAction, NotSignedIn } from "@/lib/fleetops-api";

const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/;
const UUID_V4 = /^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/;

/**
 * Dispatch a load (WF-03, #91): one call to the API's command, with the form's idempotency key (CR-14), so a
 * double click dispatches once. Only a fixed code goes back in the URL.
 */
export async function POST(request: Request) {
  if (!isSameOriginPost(request)) {
    return new NextResponse("Forbidden", { status: 403 });
  }
  const form = await request.formData();
  const loadId = String(form.get("loadId") ?? "").trim().toLowerCase();
  const idempotencyKey = String(form.get("idempotencyKey") ?? "").trim().toLowerCase();
  const back = (query: string) => NextResponse.redirect(new URL(`/dispatch?${query}`, process.env.APP_BASE_URL), 303);
  if (!UUID.test(loadId) || !UUID_V4.test(idempotencyKey)) {
    return back("deliveryError=invalid-request");
  }
  try {
    const result = await apiAction(`/api/v1/loads/${loadId}/dispatch`, { method: "POST", idempotencyKey });
    return result.ok ? back("done=dispatched") : back(`deliveryError=${encodeURIComponent(result.code)}`);
  } catch (error) {
    if (error instanceof NotSignedIn) {
      return NextResponse.redirect(new URL("/auth/login?returnTo=/dispatch", process.env.APP_BASE_URL), 303);
    }
    throw error;
  }
}
