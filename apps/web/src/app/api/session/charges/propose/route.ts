import { NextResponse } from "next/server";

import { checkNewCharge, keptCookieName, NEW_CHARGE_COOKIE, type NewChargeForm, newKeptToken } from "@/lib/charges";
import { getAuth } from "@/lib/auth";
import { isSameOriginPost } from "@/lib/csrf";
import { apiAction, callApi, NotSignedIn } from "@/lib/fleetops-api";

type Stop = { stopId: string; arrivedAt: string | null; departedAt: string | null };

/**
 * PB-02b.1 charge management: enter a new charge on a load from the load's charge page. One API command
 * (POST /loads/{id}/charges) with the form's idempotency key, so a second press can't enter it twice. The API owns
 * every rule: who may propose (charges.propose), the order's terms version and currency, evidence that fits the
 * charge type, and possible duplicates. A possible duplicate comes back with the matching charges; the person sees
 * them and may confirm the new charge with a reason (confirmDuplicate + duplicateReason), which the API records.
 * A detention or layover period is never typed or converted here: it is the stop's recorded arrival and departure,
 * read from the API as instants.
 */
export async function POST(request: Request) {
  if (!isSameOriginPost(request)) {
    return new NextResponse("Forbidden", { status: 403 });
  }
  const data = await request.formData();
  const text = (name: string) => String(data.get(name) ?? "").trim();
  const form: NewChargeForm = {
    loadId: text("loadId").toLowerCase(),
    idempotencyKey: text("idempotencyKey").toLowerCase(),
    termsVersion: /^\d{1,6}$/.test(text("termsVersion")) ? Number(text("termsVersion")) : -1,
    type: text("type"),
    quantity: text("quantity") || "1",
    unitAmount: text("unitAmount"),
    currency: text("currency"),
    taxable: text("taxable") === "yes",
    description: text("description"),
    stopId: text("stopId").toLowerCase(),
    stopPeriod: text("stopPeriod") === "yes",
    reference: text("reference"),
    documentId: text("documentId").toLowerCase(),
    confirmDuplicate: text("confirmDuplicate") === "yes",
    duplicateReason: text("duplicateReason"),
  };
  const shown = /^\d{1,3}$/.test(text("shown")) ? text("shown") : undefined;
  const validLoad = /^[0-9a-f-]{36}$/.test(form.loadId);
  const page = (extra: Record<string, string | undefined>) => {
    const query = new URLSearchParams();
    for (const [key, value] of Object.entries({ charges: shown, ...extra })) if (value) query.set(key, value);
    return validLoad ? `/charges/${form.loadId}?${query}` : "/work";
  };
  const signIn = () =>
    NextResponse.redirect(
      new URL(`/auth/login?returnTo=${encodeURIComponent(validLoad ? `/charges/${form.loadId}` : "/work")}`, process.env.APP_BASE_URL),
      303,
    );
  const back = (code: string, matches?: string[]) => {
    // One cookie per refusal, named by a token the redirect carries, holding the load it belongs to: another tab's
    // refusal (another load, or the same load) can never fill this form (#191 review).
    const token = newKeptToken();
    const response = NextResponse.redirect(
      new URL(`${page({ error: code, form: "propose", dup: matches?.join(","), kept: token })}#new-charge`, process.env.APP_BASE_URL),
      303,
    );
    // What was typed survives the refusal for two minutes, in this browser only, for the charge page.
    const kept: Partial<Record<keyof NewChargeForm, string | boolean>> = {
      loadId: form.loadId,
      type: form.type.slice(0, 30),
      quantity: form.quantity.slice(0, 20),
      unitAmount: form.unitAmount.slice(0, 20),
      currency: form.currency.slice(0, 3),
      taxable: form.taxable,
      description: form.description.slice(0, 300),
      stopId: form.stopId.slice(0, 36),
      stopPeriod: form.stopPeriod,
      reference: form.reference.slice(0, 120),
      documentId: form.documentId.slice(0, 36),
      duplicateReason: form.duplicateReason.slice(0, 300),
    };
    response.cookies.set(keptCookieName(NEW_CHARGE_COOKIE, token)!, JSON.stringify(kept), {
      httpOnly: true,
      secure: process.env.APP_BASE_URL?.startsWith("https:") ?? true,
      sameSite: "strict",
      path: "/charges",
      maxAge: 120,
    });
    return response;
  };

  const auth = getAuth();
  if (!auth || !(await auth.client.getSession().catch(() => null))) return signIn();
  const refused = checkNewCharge(form);
  if (refused) return validLoad ? back(refused) : NextResponse.redirect(new URL("/work", process.env.APP_BASE_URL), 303);

  try {
    let start: string | null = null;
    let end: string | null = null;
    if (form.stopPeriod) {
      const load = await callApi<{ stops: Stop[] }>(`/api/v1/loads/${form.loadId}`);
      if (load.kind !== "ok") return back(load.kind === "no-access" ? "not-allowed" : load.kind === "not-found" ? "invalid-evidence" : "unavailable");
      const stop = load.data.stops.find((s) => s.stopId === form.stopId);
      if (!stop) return back("invalid-evidence");
      if (!stop.arrivedAt || !stop.departedAt) return back("period-not-recorded");
      start = stop.arrivedAt;
      end = stop.departedAt;
    }
    const evidence =
      form.stopId || start || form.reference || form.documentId
        ? { stopId: form.stopId || null, start, end, reference: form.reference || null, documentId: form.documentId || null }
        : null;
    const result = await apiAction(`/api/v1/loads/${form.loadId}/charges`, {
      method: "POST",
      idempotencyKey: form.idempotencyKey,
      body: {
        type: form.type,
        quantity: form.quantity,
        unitAmount: form.unitAmount,
        currency: form.currency,
        taxable: form.taxable,
        description: form.description || null,
        evidence,
        termsVersion: form.termsVersion,
        ...(form.confirmDuplicate ? { confirmDuplicate: true, duplicateReason: form.duplicateReason } : {}),
      },
    });
    if (!result.ok) {
      return back(result.status >= 500 ? "unavailable" : result.code, result.matches);
    }
    // A successful retry drops the refusal's kept values (the form it came from names them).
    const response = NextResponse.redirect(new URL(`${page({ done: "charge-proposed" })}#charges-title`, process.env.APP_BASE_URL), 303);
    const previous = keptCookieName(NEW_CHARGE_COOKIE, text("kept"));
    if (previous) response.cookies.delete({ name: previous, path: "/charges" });
    return response;
  } catch (error) {
    if (error instanceof NotSignedIn) return signIn();
    return back("unavailable");
  }
}
