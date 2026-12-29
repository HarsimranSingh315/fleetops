/**
 * PB-02b.1 charge decisions: the pure parts. The API owns every rule (who may approve, reject, withdraw, void or
 * revise; separation of duties; the sole-approver exception; terms and currency checks) and every amount. This
 * module only names things, lists the choices the API accepts, and checks a form's shape before it is sent.
 */

export type ChargeView = {
  id: string;
  loadId: string;
  orderId: string;
  termsVersion: number;
  type: string;
  description: string | null;
  quantity: string;
  unitAmount: string;
  amount: string;
  currency: string;
  taxable: boolean;
  stopId: string | null;
  periodStart: string | null;
  periodEnd: string | null;
  externalReference: string | null;
  evidenceId: string | null;
  revisesChargeId: string | null;
  proposedBy: string;
  changedBy: string;
  status: string;
  version: number;
  reason: string | null;
  selfApproved: boolean;
  selfApprovalReason: string | null;
  changedAt: string;
  permittedActions: string[];
  selfApproval: boolean;
};

export type ChargeHistoryEntry = { version: number; status: string; changedBy: string; changedAt: string; selfApproved: boolean };
export type ChargeDetail = { charge: ChargeView; history: ChargeHistoryEntry[] };
export type ChargeTotal = { currency: string; approved: string; proposed: string };
export type LoadCharges = { loadId: string; items: ChargeView[]; totals: ChargeTotal[] };

export const CHARGE_TYPES: Record<string, string> = {
  line_haul: "Line haul",
  fuel_surcharge: "Fuel surcharge",
  detention: "Detention",
  layover: "Layover",
  lumper: "Lumper",
  extra_stop: "Extra stop",
  tonu: "Truck ordered, not used",
  toll: "Toll",
  driver_assistance: "Driver assistance",
  redelivery: "Redelivery",
  other: "Other",
};

export const CHARGE_STATUS: Record<string, { label: string; tone: string }> = {
  proposed: { label: "Waiting for approval", tone: "warn" },
  approved: { label: "Approved", tone: "good" },
  rejected: { label: "Rejected", tone: "bad" },
  withdrawn: { label: "Withdrawn", tone: "neutral" },
  voided: { label: "Voided", tone: "neutral" },
};

/** The reject reasons the API accepts (ChargeService); "other" needs a written explanation. */
export const REJECT_REASONS: Record<string, string> = {
  not_supported_by_evidence: "Not supported by the evidence",
  not_in_agreement: "Not in the agreement with the customer",
  wrong_amount: "Wrong amount",
  duplicate: "Duplicate of another charge",
  other: "Other (explain)",
};

/** Charge types tied to a stop (ChargeRules.STOP_TYPES); detention and layover also carry a time period. */
export const STOP_TYPES = ["detention", "layover", "lumper", "extra_stop"];
export const PERIOD_TYPES = ["detention", "layover"];

/** Document types a load can hold (DocumentService.TYPES), in words. */
export const DOCUMENT_TYPES: Record<string, string> = {
  pod: "Proof of delivery",
  bol: "Bill of lading",
  rate_confirmation: "Rate confirmation",
  lumper_receipt: "Lumper receipt",
  scale_ticket: "Scale ticket",
  other_receipt: "Other receipt",
};

/**
 * Which stored documents can be evidence for a charge type (ChargeEligibility.REQUIRED_EVIDENCE): a lumper charge
 * only a lumper receipt, an "other" charge only a receipt or scale ticket; any other type any document of the load.
 * Used to offer only fitting documents; the API checks again (evidence-wrong-type).
 */
export const EVIDENCE_TYPES: Record<string, string[]> = { lumper: ["lumper_receipt"], other: ["other_receipt", "scale_ticket"] };
export const evidenceFits = (chargeType: string, documentType: string) =>
  !EVIDENCE_TYPES[chargeType] || EVIDENCE_TYPES[chargeType].includes(documentType);

/** A stored document of the load as the API lists it (financial documents may hide their file name). */
export type LoadDocument = {
  documentId: string;
  documentType: string;
  version: number;
  fileName: string | null;
  uploadedAt: string;
};

/** The documents a person may attach to a charge of this type, newest first. */
export function evidenceChoices(chargeType: string, documents: LoadDocument[]): LoadDocument[] {
  return documents.filter((d) => evidenceFits(chargeType, d.documentType)).sort((a, b) => b.uploadedAt.localeCompare(a.uploadedAt));
}

export const documentLabel = (d: LoadDocument) =>
  `${DOCUMENT_TYPES[d.documentType] ?? d.documentType}, version ${d.version}${d.fileName ? ` (${d.fileName})` : ""}, uploaded ${d.uploadedAt.slice(0, 10)}`;

export const chargeTypeName = (type: string) => CHARGE_TYPES[type] ?? type.replaceAll("_", " ");
export const chargeStatus = (status: string) => CHARGE_STATUS[status] ?? { label: status, tone: "neutral" };

/** A stored rejection reason ("wrong_amount", "other: …") in words. */
export function reasonText(reason: string | null): string | null {
  if (!reason) return null;
  if (reason.startsWith("other: ")) return reason.slice(7);
  return REJECT_REASONS[reason] ?? reason;
}

/** Charges are shown ten at a time; "Show more" adds ten (bounded: at most 200 on one page, ten detail reads). */
export const CHARGE_PAGE = 10;
export const CHARGE_PAGE_MAX = 200;

/** How many charges to show, from the URL ("?charges=20"): multiples of ten, at least ten, at most 200. */
export function chargesShown(raw: unknown): number {
  const value = typeof raw === "string" && /^\d{1,3}$/.test(raw) ? Number(raw) : CHARGE_PAGE;
  return Math.min(CHARGE_PAGE_MAX, Math.max(CHARGE_PAGE, Math.ceil(value / CHARGE_PAGE) * CHARGE_PAGE));
}

/**
 * The order charges are listed in: the charges the selected blocker names first, then pending ones, then rejected
 * charges nobody has revised yet (so they can be recovered), then the rest. A work item lists only its own charges
 * and unrevised rejections; the load's own charge page (`everything`) lists them all. Newest first within each
 * group. Nothing is dropped: the caller pages through it.
 */
export function orderCharges(all: ChargeView[], named: readonly string[], everything = false): ChargeView[] {
  const revised = new Set(all.map((c) => c.revisesChargeId).filter(Boolean));
  const unrevised = (c: ChargeView) => c.status === "rejected" && !revised.has(c.id);
  const group = (c: ChargeView) => (named.includes(c.id) ? 0 : c.status === "proposed" ? 1 : unrevised(c) ? 2 : 3);
  return all
    .filter((c) => everything || named.includes(c.id) || unrevised(c))
    .sort((a, b) => group(a) - group(b) || b.changedAt.localeCompare(a.changedAt));
}

/** @deprecated kept for the first PB-02b.1 tests; same as orderCharges(all, named). */
export const chargesForItem = (all: ChargeView[], named: readonly string[]) => orderCharges(all, named);

export const CHARGE_ACTIONS = ["approve", "reject", "withdraw", "void", "revise", "update"] as const;
export type ChargeAction = (typeof CHARGE_ACTIONS)[number];

const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/;
const UUID_V4 = /^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/;
/** Same shapes the API checks (ChargeRules): unit up to 12 digits and 2 decimals; quantity up to 9 and 3. */
const DECIMAL = /^\d{1,12}(\.\d{1,2})?$/;
const QUANTITY = /^\d{1,9}(\.\d{1,3})?$/;
const hasControl = (text: string) => /[\u0000-\u001f\u007f-\u009f]/.test(text);

export type ChargeForm = {
  termsVersion: number;
  loadId: string;
  chargeId: string;
  expectedVersion: number;
  idempotencyKey: string;
  reason: string;
  explanation: string;
  selfApprovalReason: string;
  quantity: string;
  unitAmount: string;
  description: string;
};

/**
 * Checks a submitted charge form's shape. Returns the API refusal code a person would get anyway, so the page can
 * explain it the same way; null when the form may go to the API (which still decides).
 */
export function checkChargeForm(action: ChargeAction, form: ChargeForm, selfApproval: boolean): string | null {
  if (!UUID.test(form.loadId) || !UUID.test(form.chargeId) || !UUID_V4.test(form.idempotencyKey)) return "invalid-request";
  if (!Number.isInteger(form.expectedVersion) || form.expectedVersion < 0) return "invalid-request";
  const text = (value: string, max: number, required: boolean) =>
    value === "" ? !required : value.length <= max && !hasControl(value);
  switch (action) {
    case "approve":
      return selfApproval && !text(form.selfApprovalReason, 200, true) ? "invalid-reason" : null;
    case "reject":
      if (!(form.reason in REJECT_REASONS)) return "invalid-reason";
      return form.reason === "other" && !text(form.explanation, 300, true) ? "invalid-reason" : null;
    case "withdraw":
      return text(form.reason, 300, false) ? null : "invalid-reason";
    case "void":
      return text(form.reason, 300, true) ? null : "invalid-reason";
    case "revise":
    case "update":
      if (!Number.isInteger(form.termsVersion) || form.termsVersion < 1) return "invalid-request";
      if (!QUANTITY.test(form.quantity) || !DECIMAL.test(form.unitAmount)) return "invalid-charge";
      return text(form.description, 300, false) ? null : "invalid-charge";
  }
}

/** A new charge as typed on the load's charge page (PB-02b.1 charge management). */
export type NewChargeForm = {
  loadId: string;
  idempotencyKey: string;
  termsVersion: number;
  type: string;
  quantity: string;
  unitAmount: string;
  currency: string;
  taxable: boolean;
  description: string;
  stopId: string;
  /** Take the period from the stop's recorded arrival and departure (detention, layover). */
  stopPeriod: boolean;
  reference: string;
  documentId: string;
  confirmDuplicate: boolean;
  duplicateReason: string;
};

/** The order terms a new-charge form works with. */
export type FormTerms = { termsVersion: number; currency: string };

/**
 * The terms a page update brought, when they are newer than the ones a form was opened with; otherwise null. An older
 * version is never "newer": going back can show a page the browser kept from before the change.
 */
export const newerTerms = (opened: FormTerms, latest: FormTerms): FormTerms | null =>
  latest.termsVersion > opened.termsVersion ? latest : null;

/** The shape checks the API would refuse anyway; null when the new charge may be sent (the API still decides). */
export function checkNewCharge(form: NewChargeForm): string | null {
  if (!UUID.test(form.loadId) || !UUID_V4.test(form.idempotencyKey)) return "invalid-request";
  if (!Number.isInteger(form.termsVersion) || form.termsVersion < 1) return "terms-required";
  if (!(form.type in CHARGE_TYPES)) return "invalid-charge";
  if (!QUANTITY.test(form.quantity) || !DECIMAL.test(form.unitAmount)) return "invalid-charge";
  if (form.currency !== "CAD" && form.currency !== "USD") return "currency-mismatch";
  const text = (value: string, max: number) => value.length <= max && !hasControl(value);
  if (!text(form.description, 300) || (form.type === "other" && form.description === "")) return "invalid-charge";
  if (form.stopId !== "" && (!UUID.test(form.stopId) || !STOP_TYPES.includes(form.type))) return "invalid-evidence";
  if (form.stopPeriod && (!PERIOD_TYPES.includes(form.type) || form.stopId === "")) return "invalid-evidence";
  if (!text(form.reference, 120) || (form.reference !== "" && form.reference.trim() === "")) return "invalid-evidence";
  if (form.documentId !== "" && !UUID.test(form.documentId)) return "invalid-evidence";
  if (form.type === "other" && form.documentId === "") return "evidence-required";
  if (form.confirmDuplicate && (form.duplicateReason.trim() === "" || !text(form.duplicateReason, 300))) return "duplicate-reason-required";
  return null;
}

/**
 * The evidence a person chose while changing or revising a charge on the load page: `documentId` is "keep" (the
 * charge's current document), "" (none) or a document id; `reference` up to 120 characters. Null when acceptable.
 */
export function checkEvidenceChoice(documentId: string, reference: string): string | null {
  if (documentId !== "keep" && documentId !== "" && !UUID.test(documentId)) return "invalid-evidence";
  if (reference.length > 120 || hasControl(reference) || (reference !== "" && reference.trim() === "")) return "invalid-evidence";
  return null;
}

/** Plain messages for the API's charge refusals. */
export function chargeErrorMessage(code: string): string {
  const messages: Record<string, string> = {
    "stale-version": "Someone changed this charge while you were looking. The latest version is shown; check it and try again.",
    "invalid-transition": "This charge has moved on (approved, rejected or withdrawn by someone else). The latest version is shown.",
    "independent-approval-required": "Someone other than the person who entered this charge must approve it.",
    "self-approval-not-allowed": "You entered this charge, so you can't approve it here. Ask another approver.",
    "sole-approver-required": "Only the organization's sole approver can approve their own charge, with a reason.",
    "terms-required": "The order has no confirmed commercial terms yet. Set the billing customer and terms first.",
    "stale-terms": "The order's commercial terms changed while you were working. Nothing was saved. Review the current terms version shown below and submit again.",
    "currency-mismatch": "The charge's currency doesn't match the order's billing currency.",
    "invalid-reason": "Give a reason (up to 300 characters; a sole-approver reason up to 200).",
    "invalid-charge": "Check the quantity, unit amount and description. Amounts use a dot for decimals, no commas.",
    "invalid-revision": "Only a rejected charge can be revised into a new one.",
    "possible-duplicate": "A charge like this already exists on the load (same document, reference, stop or overlapping time). Nothing was saved. Check the matching charge below; if this one is really separate, confirm it with a reason.",
    "amount-too-large": "That amount is larger than FleetOps accepts.",
    "evidence-wrong-type": "That document can't be evidence for this kind of charge. Choose a fitting document (a lumper charge needs a lumper receipt).",
    "evidence-required": "An \"Other\" charge needs a description and a receipt or scale ticket as evidence.",
    "invalid-evidence": "Check the evidence: the stop, the reference (up to 120 characters) and the document.",
    "period-not-recorded": "That stop has no recorded arrival and departure yet, so there is no period to use. Record them on the dispatch board first, or leave the period out.",
    "duplicate-reason-required": "To enter it anyway, tick the box and say why it isn't a duplicate (up to 300 characters).",
    "terms-missing": "This load's order has no commercial terms yet, so charges can't be entered. Set the billing customer and terms first.",
    "not-allowed": "Your role can't do this.",
    "invalid-request": "The form was incomplete. Try again.",
    unavailable: "FleetOps couldn't save this just now. Nothing was changed; try again.",
  };
  return messages[code] ?? "The change was refused. The latest version is shown.";
}

/**
 * What a person typed into a refused charge form survives for two minutes, in their own browser only. Each refusal
 * gets its own cookie, named with a random token that the redirect carries (`?kept=`), and the cookie records the
 * load it belongs to. So two tabs on two loads never restore each other's values: a page restores only the cookie
 * its own URL names, and only for its own load (#191 review).
 */
export const CHARGE_FORM_COOKIE = "fo_charge_form";
export type KeptChargeForm = Partial<Pick<ChargeForm, "reason" | "explanation" | "selfApprovalReason" | "quantity" | "unitAmount" | "description">> & {
  chargeId: string;
  action: string;
  loadId?: string;
};

const KEPT_TOKEN = /^[0-9a-f]{12}$/;
/** A fresh token naming one refusal's kept-form cookie. */
export const newKeptToken = () => globalThis.crypto.randomUUID().replaceAll("-", "").slice(0, 12);
/** The cookie name for one refusal; null for a token that isn't ours (never builds a name from arbitrary input). */
export const keptCookieName = (base: string, token: unknown) => (typeof token === "string" && KEPT_TOKEN.test(token) ? `${base}_${token}` : null);

export function readKeptChargeForm(raw: string | undefined, loadId: string): KeptChargeForm | null {
  if (!raw) return null;
  try {
    const value = JSON.parse(raw) as KeptChargeForm;
    return typeof value?.chargeId === "string" && typeof value?.action === "string" && value.loadId === loadId ? value : null;
  } catch {
    return null;
  }
}

/** What a person typed into a refused new-charge form survives for two minutes, in their own browser only. */
export const NEW_CHARGE_COOKIE = "fo_new_charge";
export type KeptNewCharge = Partial<{
  loadId: string;
  type: string;
  quantity: string;
  unitAmount: string;
  currency: string;
  taxable: boolean;
  description: string;
  stopId: string;
  stopPeriod: boolean;
  reference: string;
  documentId: string;
  duplicateReason: string;
}>;

export function readKeptNewCharge(raw: string | undefined, loadId: string): KeptNewCharge | null {
  if (!raw) return null;
  try {
    const value = JSON.parse(raw) as unknown;
    if (!value || typeof value !== "object" || Array.isArray(value)) return null;
    const out: KeptNewCharge = {};
    const flags = ["taxable", "stopPeriod"];
    const texts = ["loadId", "type", "quantity", "unitAmount", "currency", "description", "stopId", "reference", "documentId", "duplicateReason"];
    for (const [key, v] of Object.entries(value as Record<string, unknown>)) {
      if (flags.includes(key) && typeof v === "boolean") (out as Record<string, unknown>)[key] = v;
      else if (texts.includes(key) && typeof v === "string" && v.length <= 300) (out as Record<string, unknown>)[key] = v;
    }
    // Only for the load it was typed for: a refusal on another load (another tab) never fills this form.
    return out.loadId === loadId ? out : null;
  } catch {
    return null;
  }
}
