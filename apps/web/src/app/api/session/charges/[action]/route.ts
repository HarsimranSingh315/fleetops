import { NextResponse } from "next/server";

import {
  CHARGE_ACTIONS,
  CHARGE_FORM_COOKIE,
  type ChargeAction,
  type ChargeDetail,
  type ChargeForm,
  checkChargeForm,
} from "@/lib/charges";
import { isSameOriginPost } from "@/lib/csrf";
import { apiAction, callApi, NotSignedIn } from "@/lib/fleetops-api";
import { backQuery, isItemId, workHref } from "@/lib/work";

const DONE: Record<ChargeAction, string> = {
  approve: "charge-approved",
  reject: "charge-rejected",
  withdraw: "charge-withdrawn",
  void: "charge-voided",
  revise: "charge-revised",
  update: "charge-updated",
};

/**
 * PB-02b.1: one charge decision (approve, reject, withdraw, void) or change (revise a rejected charge into a new
 * one; update a pending one) from the Action Required panel. One API command with the charge's version and the
 * form's idempotency key, so a second press or a change someone else made first can't apply twice. The API decides
 * who may do what (separation of duties, the sole-approver exception, terms and currency). For a revision the route
 * reads the original charge and the order's current terms from the API itself; the browser only sends what a
 * person can change. The person returns to the same view, filters and item (or the next item when they asked).
 */
export async function POST(request: Request, { params }: { params: Promise<{ action: string }> }) {
  if (!isSameOriginPost(request)) {
    return new NextResponse("Forbidden", { status: 403 });
  }
  const { action: raw } = await params;
  if (!(CHARGE_ACTIONS as readonly string[]).includes(raw)) {
    return new NextResponse("Not found", { status: 404 });
  }
  const action = raw as ChargeAction;
  const data = await request.formData();
  const text = (name: string) => String(data.get(name) ?? "").trim();
  const state = backQuery(text("back"));
  const itemId = text("itemId");
  const nextItem = text("then") === "next" && isItemId(text("nextItem")) ? text("nextItem") : null;
  const form: ChargeForm = {
    loadId: text("loadId").toLowerCase(),
    chargeId: text("chargeId").toLowerCase(),
    expectedVersion: /^\d{1,9}$/.test(text("expectedVersion")) ? Number(text("expectedVersion")) : -1,
    idempotencyKey: text("idempotencyKey").toLowerCase(),
    reason: text("reason"),
    explanation: text("explanation"),
    selfApprovalReason: text("selfApprovalReason"),
    quantity: text("quantity"),
    unitAmount: text("unitAmount"),
    description: text("description"),
  };
  const item = isItemId(itemId) ? itemId : undefined;

  const back = (code: string) => {
    const response = NextResponse.redirect(
      new URL(workHref(state, { item, error: code, charge: form.chargeId || undefined, form: action }), process.env.APP_BASE_URL),
      303,
    );
    const kept = {
      chargeId: form.chargeId,
      action,
      reason: form.reason.slice(0, 300),
      explanation: form.explanation.slice(0, 300),
      selfApprovalReason: form.selfApprovalReason.slice(0, 200),
      quantity: form.quantity.slice(0, 20),
      unitAmount: form.unitAmount.slice(0, 20),
      description: form.description.slice(0, 300),
    };
    response.cookies.set(CHARGE_FORM_COOKIE, JSON.stringify(kept), {
      httpOnly: true,
      secure: process.env.APP_BASE_URL?.startsWith("https:") ?? true,
      sameSite: "strict",
      path: "/work",
      maxAge: 120,
    });
    return response;
  };
  const done = () => {
    const response = NextResponse.redirect(
      new URL(workHref(state, { item: nextItem ?? item, done: DONE[action], next: nextItem ? "1" : undefined }), process.env.APP_BASE_URL),
      303,
    );
    response.cookies.delete({ name: CHARGE_FORM_COOKIE, path: "/work" });
    return response;
  };

  try {
    // The sole-approver reason is only sent when the API says this approval is one's own (selfApproval).
    let selfApproval = false;
    let detail: ChargeDetail | null = null;
    if (action === "approve" || action === "revise" || action === "update") {
      const read = await callApi<ChargeDetail>(`/api/v1/loads/${form.loadId}/charges/${form.chargeId}`);
      if (read.kind !== "ok") return back(read.kind === "no-access" ? "not-allowed" : "unavailable");
      detail = read.data;
      selfApproval = detail.charge.selfApproval;
    }
    const refused = checkChargeForm(action, form, selfApproval);
    if (refused) return back(refused);

    const base = `/api/v1/loads/${form.loadId}/charges`;
    let result;
    if (action === "revise" || action === "update") {
      const charge = detail!.charge;
      const terms = await callApi<{ current: { version: number } | null }>(`/api/v1/orders/${charge.orderId}/terms`);
      const termsVersion = terms.kind === "ok" && terms.data.current ? terms.data.current.version : charge.termsVersion;
      const proposal = {
        type: charge.type,
        quantity: form.quantity,
        unitAmount: form.unitAmount,
        currency: charge.currency,
        taxable: charge.taxable,
        description: form.description || null,
        evidence:
          charge.stopId || charge.periodStart || charge.externalReference || charge.evidenceId
            ? { stopId: charge.stopId, start: charge.periodStart, end: charge.periodEnd, reference: charge.externalReference, documentId: charge.evidenceId }
            : null,
        termsVersion,
        ...(action === "revise" ? { revisesChargeId: charge.id } : { expectedVersion: form.expectedVersion }),
      };
      result =
        action === "revise"
          ? await apiAction(base, { method: "POST", body: proposal, idempotencyKey: form.idempotencyKey })
          : await apiAction(`${base}/${form.chargeId}`, { method: "PUT", body: proposal, idempotencyKey: form.idempotencyKey });
    } else {
      const body: Record<string, unknown> = { expectedVersion: form.expectedVersion };
      if (action === "reject") {
        body.reason = form.reason;
        if (form.reason === "other") body.explanation = form.explanation;
      } else if ((action === "withdraw" || action === "void") && form.reason) {
        body.reason = form.reason;
      } else if (action === "approve" && selfApproval) {
        body.selfApprovalReason = form.selfApprovalReason;
      }
      result = await apiAction(`${base}/${form.chargeId}/${action}`, { method: "POST", body, idempotencyKey: form.idempotencyKey });
    }
    if (!result.ok) {
      return back(result.status >= 500 ? "unavailable" : result.code);
    }
    return done();
  } catch (error) {
    if (error instanceof NotSignedIn) {
      return NextResponse.redirect(new URL("/auth/login?returnTo=/work", process.env.APP_BASE_URL), 303);
    }
    return back("unavailable");
  }
}
