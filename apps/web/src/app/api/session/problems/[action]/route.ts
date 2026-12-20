import { NextResponse } from "next/server";

import { getAuth } from "@/lib/auth";
import { isSameOriginPost } from "@/lib/csrf";
import { apiAction, NotSignedIn } from "@/lib/fleetops-api";
import {
  checkProblemForm,
  newProblemToken,
  PROBLEM_ACTIONS,
  problemCookieName,
  type ProblemAction,
  type ProblemForm,
} from "@/lib/problems";
import { backQuery, isItemId, workHref } from "@/lib/work";

const DONE: Record<ProblemAction, string> = {
  open: "problem-opened",
  update: "problem-updated",
  resolve: "problem-resolved",
  cancel: "problem-cancelled",
  release: "hold-released",
};

/**
 * PB-02b.2: one problem command (open, change, resolve, cancel, release a billing hold) from the load's problems page
 * or the Action Required panel. One API command with the problem's version and the form's idempotency key, so a
 * second press or a change someone else made first can't apply twice. The API decides who may do what
 * (problems.manage; billing.hold_release and never by the person who set the hold) and keeps the audit history.
 */
export async function POST(request: Request, { params }: { params: Promise<{ action: string }> }) {
  if (!isSameOriginPost(request)) {
    return new NextResponse("Forbidden", { status: 403 });
  }
  const { action: raw } = await params;
  if (!(PROBLEM_ACTIONS as readonly string[]).includes(raw)) {
    return new NextResponse("Not found", { status: 404 });
  }
  const action = raw as ProblemAction;
  const data = await request.formData();
  // Browsers send line breaks as CRLF; the API accepts only LF inside text.
  const text = (name: string) => String(data.get(name) ?? "").replaceAll("\r\n", "\n").trim();
  const form: ProblemForm = {
    loadId: text("loadId").toLowerCase(),
    problemId: text("problemId").toLowerCase(),
    expectedVersion: /^\d{1,9}$/.test(text("expectedVersion")) ? Number(text("expectedVersion")) : -1,
    idempotencyKey: text("idempotencyKey").toLowerCase(),
    type: text("type"),
    priority: text("priority"),
    billingImpact: text("billingImpact"),
    responsibleMembershipId: text("responsibleMembershipId").toLowerCase(),
    summary: text("summary"),
    evidenceDocumentId: text("evidenceDocumentId").toLowerCase(),
    text: text("text"),
  };
  const onLoadPage = text("origin") === "load";
  const validLoad = /^[0-9a-f-]{36}$/.test(form.loadId);
  const state = backQuery(text("back"));
  const item = isItemId(text("itemId")) ? text("itemId") : undefined;

  const target = (extra: Record<string, string | undefined>, anchor: string) => {
    if (onLoadPage && validLoad) {
      const query = new URLSearchParams();
      for (const [key, value] of Object.entries(extra)) if (value) query.set(key, value);
      return `/problems/${form.loadId}?${query}${anchor}`;
    }
    return `${workHref(state, { item, ...extra })}${anchor}`;
  };
  const signIn = () =>
    NextResponse.redirect(
      new URL(`/auth/login?returnTo=${encodeURIComponent(onLoadPage && validLoad ? `/problems/${form.loadId}` : "/work")}`, process.env.APP_BASE_URL),
      303,
    );
  const back = (code: string) => {
    const token = newProblemToken();
    const anchor = action === "open" ? "#new-problem" : form.problemId ? `#problem-${form.problemId}` : "";
    const response = NextResponse.redirect(
      new URL(target({ error: code, problem: form.problemId || undefined, form: `problem-${action}`, kept: token }, anchor), process.env.APP_BASE_URL),
      303,
    );
    const kept = {
      loadId: form.loadId,
      problemId: form.problemId,
      action,
      type: form.type.slice(0, 30),
      priority: form.priority.slice(0, 10),
      billingImpact: form.billingImpact.slice(0, 10),
      responsibleMembershipId: form.responsibleMembershipId.slice(0, 36),
      summary: form.summary.slice(0, 300),
      evidenceDocumentId: form.evidenceDocumentId.slice(0, 36),
      text: form.text.slice(0, 300),
    };
    response.cookies.set(problemCookieName(token)!, JSON.stringify(kept), {
      httpOnly: true,
      secure: process.env.APP_BASE_URL?.startsWith("https:") ?? true,
      sameSite: "strict",
      path: onLoadPage ? "/problems" : "/work",
      maxAge: 120,
    });
    return response;
  };

  const auth = getAuth();
  if (!auth || !(await auth.client.getSession().catch(() => null))) return signIn();
  if (!validLoad) return NextResponse.redirect(new URL("/work", process.env.APP_BASE_URL), 303);
  const refused = checkProblemForm(action, form);
  if (refused) return back(refused);

  const base = `/api/v1/loads/${form.loadId}/problems`;
  try {
    let result;
    if (action === "open" || action === "update") {
      const fields = {
        priority: form.priority,
        billingImpact: form.billingImpact,
        responsibleMembershipId: form.responsibleMembershipId,
        summary: form.summary,
        evidenceDocumentId: form.evidenceDocumentId || null,
      };
      result =
        action === "open"
          ? await apiAction(base, { method: "POST", idempotencyKey: form.idempotencyKey, body: { type: form.type, ...fields } })
          : await apiAction(`${base}/${form.problemId}`, {
              method: "PUT",
              idempotencyKey: form.idempotencyKey,
              body: { expectedVersion: form.expectedVersion, ...fields },
            });
    } else {
      const path = action === "release" ? "release-hold" : action;
      result = await apiAction(`${base}/${form.problemId}/${path}`, {
        method: "POST",
        idempotencyKey: form.idempotencyKey,
        body: { expectedVersion: form.expectedVersion, text: form.text },
      });
    }
    if (!result.ok) return back(result.status >= 500 ? "unavailable" : result.code);
    const previous = problemCookieName(text("kept"));
    const response = NextResponse.redirect(
      new URL(target({ done: DONE[action], problem: form.problemId || undefined }, "#problems-title"), process.env.APP_BASE_URL),
      303,
    );
    if (previous) response.cookies.delete({ name: previous, path: onLoadPage ? "/problems" : "/work" });
    return response;
  } catch (error) {
    if (error instanceof NotSignedIn) return signIn();
    return back("unavailable");
  }
}
