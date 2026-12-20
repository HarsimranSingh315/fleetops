import { NextResponse } from "next/server";

import {
  CHARGE_ACTIONS,
  CHARGE_FORM_COOKIE,
  type ChargeAction,
  checkEvidenceChoice,
  keptCookieName,
  newKeptToken,
  type ChargeDetail,
  type ChargeForm,
  checkChargeForm,
} from "@/lib/charges";
import { getAuth } from "@/lib/auth";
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
 * one; update a pending one) from the Action Required panel or the load's charge page. One API command with the
 * charge's version and the form's idempotency key, so a second press or a change someone else made first can't
 * apply twice. The API decides who may do what (separation of duties, the sole-approver exception, terms and
 * currency). For a revision the route reads the original charge from the API; the browser sends only what a person
 * can change plus the terms version they were shown, so terms that changed meanwhile are refused (stale-terms),
 * never silently adopted. The person returns to where they were (or the next charge decision when they ticked it).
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
  const nextPage = nextItem && /^\d{1,4}$/.test(text("nextPage")) ? Number(text("nextPage")) : null;
  const onLoadPage = text("origin") === "load";
  const shown = /^\d{1,3}$/.test(text("shown")) ? text("shown") : undefined;
  // A session that ended while the page was open: nothing is sent to the API; the person signs in and comes back
  // to the page the form was on (a fixed path, never a URL from the form).
  const signIn = () => {
    const loadId = text("loadId").toLowerCase();
    const returnTo = onLoadPage && /^[0-9a-f-]{36}$/.test(loadId) ? `/charges/${loadId}` : "/work";
    return NextResponse.redirect(new URL(`/auth/login?returnTo=${encodeURIComponent(returnTo)}`, process.env.APP_BASE_URL), 303);
  };
  const auth = getAuth();
  if (!auth || !(await auth.client.getSession().catch(() => null))) return signIn();
  const form: ChargeForm = {
    termsVersion: /^\d{1,6}$/.test(text("termsVersion")) ? Number(text("termsVersion")) : -1,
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

  const loadPage = (extra: Record<string, string | undefined>) => {
    const query = new URLSearchParams();
    for (const [key, value] of Object.entries({ charges: shown, ...extra })) if (value) query.set(key, value);
    return `/charges/${form.loadId}?${query}`;
  };
  const back = (code: string) => {
    // One cookie per refusal, named by a token the redirect carries and tied to the load (#191 review).
    const token = newKeptToken();
    const target = onLoadPage
      ? loadPage({ error: code, charge: form.chargeId || undefined, form: action, kept: token })
      : workHref(state, { item, error: code, charge: form.chargeId || undefined, form: action, kept: token });
    const response = NextResponse.redirect(new URL(target, process.env.APP_BASE_URL), 303);
    const kept = {
      loadId: form.loadId,
      chargeId: form.chargeId,
      action,
      reason: form.reason.slice(0, 300),
      explanation: form.explanation.slice(0, 300),
      selfApprovalReason: form.selfApprovalReason.slice(0, 200),
      quantity: form.quantity.slice(0, 20),
      unitAmount: form.unitAmount.slice(0, 20),
      description: form.description.slice(0, 300),
    };
    response.cookies.set(keptCookieName(CHARGE_FORM_COOKIE, token)!, JSON.stringify(kept), {
      httpOnly: true,
      secure: process.env.APP_BASE_URL?.startsWith("https:") ?? true,
      sameSite: "strict",
      // Kept for the page the form came from: the work panel or the load's charge page.
      path: onLoadPage ? "/charges" : "/work",
      maxAge: 120,
    });
    return response;
  };
  const done = () => {
    const target = onLoadPage
      ? loadPage({ done: DONE[action] })
      : workHref(nextPage !== null ? { ...state, page: nextPage } : state, {
          item: nextItem ?? item,
          done: DONE[action],
          next: nextItem ? "1" : undefined,
        });
    const response = NextResponse.redirect(new URL(target, process.env.APP_BASE_URL), 303);
    const previous = keptCookieName(CHARGE_FORM_COOKIE, text("kept"));
    if (previous) response.cookies.delete({ name: previous, path: onLoadPage ? "/charges" : "/work" });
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
    // On the load page a change or revision may replace the evidence (another fitting document, a new reference);
    // without these fields (the Action Required panel) the charge's evidence is kept as it is.
    const choosesEvidence = (action === "revise" || action === "update") && data.has("evidenceDocument");
    const chosenDocument = text("evidenceDocument").toLowerCase();
    const chosenReference = text("evidenceReference");
    if (choosesEvidence) {
      const wrong = checkEvidenceChoice(chosenDocument, chosenReference);
      if (wrong) return back(wrong);
    }

    const base = `/api/v1/loads/${form.loadId}/charges`;
    let result;
    if (action === "revise" || action === "update") {
      const charge = detail!.charge;
      const proposal = {
        type: charge.type,
        quantity: form.quantity,
        unitAmount: form.unitAmount,
        currency: charge.currency,
        taxable: charge.taxable,
        description: form.description || null,
        evidence: (() => {
          const reference = choosesEvidence ? chosenReference || null : charge.externalReference;
          const documentId = choosesEvidence ? (chosenDocument === "keep" ? charge.evidenceId : chosenDocument || null) : charge.evidenceId;
          return charge.stopId || charge.periodStart || reference || documentId
            ? { stopId: charge.stopId, start: charge.periodStart, end: charge.periodEnd, reference, documentId }
            : null;
        })(),
        // The version the person was shown; the API refuses it if the terms changed meanwhile (stale-terms).
        termsVersion: form.termsVersion,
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
    if (error instanceof NotSignedIn) return signIn();
    return back("unavailable");
  }
}
