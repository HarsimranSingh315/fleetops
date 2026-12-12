import { NextResponse } from "next/server";

import { isSameOriginPost } from "@/lib/csrf";
import { LOCAL_DATE_TIME } from "@/lib/dispatch";
import { type LoadView, recordedOutsideWindow } from "@/lib/dispatch";
import { apiAction, NotSignedIn } from "@/lib/fleetops-api";

const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/;
const UUID_V4 = /^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/;

/**
 * Record an arrival or departure at a stop (WF-03, #91; DSP-10 office side): one call to the API's command with
 * the panel's idempotency key (CR-14). The API decides whether it is the next event and whether the time is
 * valid; on a refusal the panel comes back for the same load with a fixed code.
 */
export async function POST(request: Request) {
  if (!isSameOriginPost(request)) {
    return new NextResponse("Forbidden", { status: 403 });
  }
  const form = await request.formData();
  const field = (name: string) => String(form.get(name) ?? "").trim();
  const loadId = field("loadId").toLowerCase();
  const stopId = field("stopId").toLowerCase();
  const type = field("type");
  const occurredAt = field("occurredAt");
  const idempotencyKey = field("idempotencyKey").toLowerCase();
  const back = (query: string) => NextResponse.redirect(new URL(`/dispatch?${query}`, process.env.APP_BASE_URL), 303);
  if (!UUID.test(loadId) || !UUID.test(stopId) || (type !== "arrived" && type !== "departed") || !UUID_V4.test(idempotencyKey)) {
    return back("deliveryError=invalid-request");
  }
  const again = (code: string) => back(`${new URLSearchParams({ event: loadId, deliveryError: code })}#event-panel`);
  if (!LOCAL_DATE_TIME.test(occurredAt)) {
    return again("invalid-time");
  }
  try {
    const result = await apiAction<LoadView>(`/api/v1/loads/${loadId}/stops/${stopId}/events`, {
      method: "POST",
      body: { type, occurredAt },
      idempotencyKey,
    });
    if (!result.ok) {
      return again(result.code);
    }
    // Saved. PR A (#95): if the time is outside the assignment window, say so (a warning, not a refusal).
    const outside = result.data !== null && recordedOutsideWindow(result.data, stopId, type);
    return back(outside ? `done=${type}&warn=outside-window` : `done=${type}`);
  } catch (error) {
    if (error instanceof NotSignedIn) {
      return NextResponse.redirect(new URL("/auth/login?returnTo=/dispatch", process.env.APP_BASE_URL), 303);
    }
    throw error;
  }
}
