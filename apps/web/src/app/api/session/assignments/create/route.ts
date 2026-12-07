import { NextResponse } from "next/server";

import { isSameOriginPost } from "@/lib/csrf";
import { LOCAL_DATE_TIME } from "@/lib/dispatch";
import { apiAction, NotSignedIn } from "@/lib/fleetops-api";

const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/;
const UUID_V4 = /^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/;

/**
 * Save an assignment (WF-02, #87): one call to the API's one command. The panel's idempotency key goes with
 * it (CR-14), so sending the same panel twice creates one assignment. The API decides who may assign and
 * whether the driver and truck are free; on a refusal the panel comes back for the same load and window,
 * with fresh availability. Only IDs, times and a fixed code go in the URL, never names.
 */
export async function POST(request: Request) {
  if (!isSameOriginPost(request)) {
    return new NextResponse("Forbidden", { status: 403 });
  }
  const form = await request.formData();
  const field = (name: string) => String(form.get(name) ?? "").trim().toLowerCase();
  const loadId = field("loadId");
  const driverId = field("driverId");
  const truckId = field("truckId");
  const idempotencyKey = field("idempotencyKey");
  const start = String(form.get("start") ?? "").trim();
  const end = String(form.get("end") ?? "").trim();
  if (!UUID.test(loadId)) {
    return NextResponse.redirect(new URL("/dispatch", process.env.APP_BASE_URL), 303);
  }
  const back = (code: string) => {
    const query = new URLSearchParams({ assign: loadId, error: code });
    if (LOCAL_DATE_TIME.test(start) && LOCAL_DATE_TIME.test(end)) {
      query.set("start", start);
      query.set("end", end);
    }
    return NextResponse.redirect(new URL(`/dispatch?${query}#assign-panel`, process.env.APP_BASE_URL), 303);
  };
  if (!LOCAL_DATE_TIME.test(start) || !LOCAL_DATE_TIME.test(end)) {
    return back("invalid-window");
  }
  if (!UUID.test(driverId) || !UUID.test(truckId)) {
    return back("invalid-resource");
  }
  if (!UUID_V4.test(idempotencyKey)) {
    return back("invalid-request");
  }
  try {
    const result = await apiAction(`/api/v1/loads/${loadId}/assignment`, {
      method: "POST",
      body: { driverId, truckId, start, end },
      idempotencyKey,
    });
    if (!result.ok) {
      return back(result.code);
    }
    return NextResponse.redirect(new URL("/dispatch?assigned=1", process.env.APP_BASE_URL), 303);
  } catch (error) {
    if (error instanceof NotSignedIn) {
      return NextResponse.redirect(new URL("/auth/login?returnTo=/dispatch", process.env.APP_BASE_URL), 303);
    }
    throw error;
  }
}
