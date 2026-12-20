/**
 * PB-02b.2 problems and billing holds: the pure parts. The API owns every rule (who may open, change, resolve or
 * cancel a problem: problems.manage; who may release a billing hold: billing.hold_release, and never the person who
 * set it; versions; audit history). This module names things, lists the choices the API accepts, decides which forms
 * to offer (display only; the API decides again) and checks a form's shape before it is sent.
 */

export type ProblemView = {
  problemId: string;
  loadId: string;
  type: string;
  priority: string;
  billingImpact: string;
  responsibleMembershipId: string;
  summary: string;
  evidenceDocumentId: string | null;
  status: string;
  resolution: string | null;
  reason: string | null;
  openedBy: string;
  openedAt: string;
  changedBy: string;
  changedAt: string;
  closedAt: string | null;
  version: number;
  holdSetBy: string | null;
};

export type ProblemHistoryEntry = {
  version: number;
  status: string;
  priority: string;
  billingImpact: string;
  responsibleMembershipId: string;
  reason: string | null;
  resolution: string | null;
  changedBy: string;
  changedAt: string;
};
export type ProblemDetail = { problem: ProblemView; history: ProblemHistoryEntry[] };

/** ProblemService.TYPES, in words (pending carrier validation, UX-01). Disputes are problems with a dispute type. */
export const PROBLEM_TYPES: Record<string, string> = {
  delay: "Delay",
  breakdown: "Breakdown",
  refused_freight: "Refused freight",
  damaged_freight: "Damaged freight",
  shortage: "Shortage",
  detention: "Detention",
  border_hold: "Border hold",
  customer_dispute: "Customer dispute",
  rate_dispute: "Rate dispute",
  missing_document: "Missing document",
  other: "Other",
};
export const PROBLEM_PRIORITIES: Record<string, string> = { critical: "Critical", high: "High", normal: "Normal" };
export const PROBLEM_STATUS: Record<string, { label: string; tone: string }> = {
  open: { label: "Open", tone: "warn" },
  resolved: { label: "Resolved", tone: "good" },
  cancelled: { label: "Cancelled", tone: "neutral" },
};

export const problemTypeName = (type: string) => PROBLEM_TYPES[type] ?? type.replaceAll("_", " ");
export const problemStatus = (status: string) => PROBLEM_STATUS[status] ?? { label: status, tone: "neutral" };
export const holdsBilling = (p: Pick<ProblemView, "billingImpact">) => p.billingImpact === "hold";

/** Open problems first, then closed ones still holding billing, then the rest; newest first within each group. */
export function orderProblems(all: ProblemView[]): ProblemView[] {
  const group = (p: ProblemView) => (p.status === "open" ? 0 : holdsBilling(p) ? 1 : 2);
  return [...all].sort((a, b) => group(a) - group(b) || b.openedAt.localeCompare(a.openedAt));
}

/**
 * Which forms to offer one person on one problem, by the same rules as ProblemService.permittedActions (display only;
 * the API checks every command again): change, resolve and cancel need problems.manage and an open problem; releasing
 * a hold needs billing.hold_release, a hold, and someone other than the person who set it.
 */
export function problemActions(p: ProblemView, me: { membershipId: string; permissions: string[]; active: boolean }) {
  const manage = me.active && me.permissions.includes("problems.manage") && p.status === "open";
  const mayRelease = me.active && me.permissions.includes("billing.hold_release") && holdsBilling(p);
  return {
    change: manage,
    resolve: manage,
    cancel: manage,
    release: mayRelease && p.holdSetBy !== me.membershipId,
    /** Why the release form isn't offered to someone who may otherwise release holds. */
    releaseBlockedOwnHold: mayRelease && p.holdSetBy === me.membershipId,
  };
}

export const PROBLEM_ACTIONS = ["open", "update", "resolve", "cancel", "release"] as const;
export type ProblemAction = (typeof PROBLEM_ACTIONS)[number];

const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/;
const UUID_V4 = /^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/;
const hasControl = (text: string) => /[\u0000-\u0009\u000b-\u001f\u007f-\u009f]/.test(text);
const text = (value: string, required: boolean) => (value.trim() === "" ? !required : value.trim().length <= 300 && !hasControl(value));

export type ProblemForm = {
  loadId: string;
  problemId: string;
  expectedVersion: number;
  idempotencyKey: string;
  type: string;
  priority: string;
  billingImpact: string;
  responsibleMembershipId: string;
  summary: string;
  evidenceDocumentId: string;
  /** Resolution (resolve) or reason (cancel, release). */
  text: string;
};

/** The refusal code the API would give anyway for a form's shape; null when it may be sent (the API still decides). */
export function checkProblemForm(action: ProblemAction, form: ProblemForm): string | null {
  if (!UUID.test(form.loadId) || !UUID_V4.test(form.idempotencyKey)) return "invalid-request";
  if (action !== "open" && (!UUID.test(form.problemId) || !Number.isInteger(form.expectedVersion) || form.expectedVersion < 0)) {
    return "invalid-request";
  }
  switch (action) {
    case "open":
    case "update":
      if (action === "open" && !(form.type in PROBLEM_TYPES)) return "invalid-problem";
      if (!(form.priority in PROBLEM_PRIORITIES)) return "invalid-problem";
      if (form.billingImpact !== "hold" && form.billingImpact !== "none") return "billing-impact-required";
      if (!UUID.test(form.responsibleMembershipId)) return "invalid-responsible";
      if (!text(form.summary, true)) return "invalid-problem";
      if (form.evidenceDocumentId !== "" && !UUID.test(form.evidenceDocumentId)) return "invalid-problem";
      return null;
    case "resolve":
      return text(form.text, true) ? null : "invalid-resolution";
    case "cancel":
    case "release":
      return text(form.text, true) ? null : "invalid-reason";
  }
}

/** Plain messages for the API's problem refusals (ProblemController) and the website's own checks. */
export function problemErrorMessage(code: string): string {
  const messages: Record<string, string> = {
    "invalid-problem": "Choose a type and a priority, and write a short summary (up to 300 characters).",
    "billing-impact-required": "Say whether this problem holds billing: choose \"Hold billing\" or \"Doesn't affect billing\".",
    "invalid-responsible": "Choose an active member of this organization as the responsible person.",
    "invalid-resolution": "Write how the problem was resolved (up to 300 characters).",
    "invalid-reason": "Write a short reason (up to 300 characters).",
    "stale-version": "Someone else changed this problem at the same time. The latest version is shown; check it and try again.",
    "invalid-transition": "This problem is already closed. The latest version is shown.",
    "use-release-hold": "To end a billing hold, use \"Release the billing hold\" with a reason.",
    "no-billing-hold": "This problem doesn't hold billing any more. The latest version is shown.",
    "independent-release-required": "You set this billing hold, so another owner or manager must release it.",
    "not-found": "That problem or document isn't on this load any more. The latest list is shown.",
    "not-allowed": "Your role can't do this.",
    "invalid-request": "The form was incomplete. Try again.",
    unavailable: "FleetOps couldn't save this just now. Nothing was changed; try again.",
  };
  return messages[code] ?? "The change was refused. The latest version is shown.";
}

/**
 * What a person typed into a refused problem form survives for two minutes, in their own browser only. Each refusal
 * has its own cookie, named by a random token the redirect carries (`?kept=`), holding the load it belongs to, so
 * two tabs never fill each other's forms (the #191 review's rule).
 */
export const PROBLEM_FORM_COOKIE = "fo_problem_form";
export type KeptProblemForm = Partial<Pick<ProblemForm, "type" | "priority" | "billingImpact" | "responsibleMembershipId" | "summary" | "evidenceDocumentId" | "text">> & {
  loadId: string;
  problemId: string;
  action: string;
};
const TOKEN = /^[0-9a-f]{12}$/;
export const newProblemToken = () => globalThis.crypto.randomUUID().replaceAll("-", "").slice(0, 12);
export const problemCookieName = (token: unknown) => (typeof token === "string" && TOKEN.test(token) ? `${PROBLEM_FORM_COOKIE}_${token}` : null);

export function readKeptProblemForm(raw: string | undefined, loadId: string): KeptProblemForm | null {
  if (!raw) return null;
  try {
    const value = JSON.parse(raw) as unknown;
    if (!value || typeof value !== "object" || Array.isArray(value)) return null;
    const fields = ["loadId", "problemId", "action", "type", "priority", "billingImpact", "responsibleMembershipId", "summary", "evidenceDocumentId", "text"];
    const out: Record<string, string> = {};
    for (const [key, v] of Object.entries(value as Record<string, unknown>)) {
      if (fields.includes(key) && typeof v === "string" && v.length <= 300) out[key] = v;
    }
    return out.loadId === loadId && typeof out.action === "string" && typeof out.problemId === "string" ? (out as KeptProblemForm) : null;
  } catch {
    return null;
  }
}

/** Bound history requests only. A hold on an older problem must still be visible and counted. */
export function problemRows(items: ProblemView[]) {
  const list = orderProblems(items);
  return { list, forHistory: list.slice(0, 50) };
}

/** Without a matching option the browser would submit "No document" on an unrelated edit. */
export function missingEvidence(id: string | undefined, documents: readonly { documentId: string }[]) {
  return !!id && !documents.some((d) => d.documentId === id);
}
