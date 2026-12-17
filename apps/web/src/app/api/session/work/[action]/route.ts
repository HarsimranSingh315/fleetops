import { NextResponse } from "next/server";

import { isSameOriginPost } from "@/lib/csrf";
import { apiAction, NotSignedIn } from "@/lib/fleetops-api";
import { backQuery, isItemId, REASON_COOKIE, workHref } from "@/lib/work";

const ACTIONS = { claim: "claim", release: "release", assign: "assign" } as const;
const DONE = { claim: "claimed", release: "released", assign: "assigned" } as const;
const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/;
const UUID_V4 = /^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/;

/**
 * Claim, give back (release) or assign one Action Required item (PB-02, #153 API). One API call with the form's
 * idempotency key (CR-14) and the item's assignment version, so a change someone else made first is refused as
 * stale instead of overwritten. The API decides who may do what. The person returns to the same view, filters and
 * selected item; on a refusal with a fixed code only (never names or reasons in the URL).
 */
export async function POST(request: Request, { params }: { params: Promise<{ action: string }> }) {
  if (!isSameOriginPost(request)) {
    return new NextResponse("Forbidden", { status: 403 });
  }
  const { action } = await params;
  if (!(action in ACTIONS)) {
    return new NextResponse("Not found", { status: 404 });
  }
  const kind = action as keyof typeof ACTIONS;
  const form = await request.formData();
  const text = (name: string) => String(form.get(name) ?? "").trim();
  const state = backQuery(text("back"));
  const itemId = text("itemId");
  const version = text("expectedVersion");
  const key = text("idempotencyKey").toLowerCase();
  const reason = text("reason");
  const assignee = text("assigneeMembershipId").toLowerCase();

  const go = (extra: Record<string, string | undefined>, keepReason = false) => {
    const target = new URL(workHref(state, extra), process.env.APP_BASE_URL);
    const response = NextResponse.redirect(target, 303);
    if (keepReason && reason) {
      response.cookies.set(REASON_COOKIE, reason.slice(0, 300), {
        httpOnly: true,
        secure: target.protocol === "https:",
        sameSite: "strict",
        path: "/work",
        maxAge: 120,
      });
    } else {
      response.cookies.delete({ name: REASON_COOKIE, path: "/work" });
    }
    return response;
  };
  if (!isItemId(itemId)) {
    return go({ error: "invalid-request" });
  }
  const back = (code: string) => go({ item: itemId, assign: kind === "assign" ? "1" : undefined, error: code }, true);
  if (!/^\d{1,9}$/.test(version) || !UUID_V4.test(key) || reason.length > 300) {
    return back(reason.length > 300 ? "invalid-reason" : "invalid-request");
  }
  if (kind === "assign" && !UUID.test(assignee)) {
    return back("invalid-person");
  }
  const body: Record<string, unknown> = { expectedVersion: Number(version) };
  if (reason) body.reason = reason;
  if (kind === "assign") body.assigneeMembershipId = assignee;
  try {
    const result = await apiAction(`/api/v1/work/items/${encodeURIComponent(itemId)}/${ACTIONS[kind]}`, {
      method: "POST",
      body,
      idempotencyKey: key,
    });
    if (!result.ok) {
      return back(result.status >= 500 ? "unavailable" : result.code);
    }
    return go({ item: itemId, done: DONE[kind] });
  } catch (error) {
    if (error instanceof NotSignedIn) {
      return NextResponse.redirect(new URL("/auth/login?returnTo=/work", process.env.APP_BASE_URL), 303);
    }
    return back("unavailable");
  }
}
