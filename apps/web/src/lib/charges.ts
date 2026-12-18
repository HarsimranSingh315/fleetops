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

export const chargeTypeName = (type: string) => CHARGE_TYPES[type] ?? type.replaceAll("_", " ");
export const chargeStatus = (status: string) => CHARGE_STATUS[status] ?? { label: status, tone: "neutral" };

/** A stored rejection reason ("wrong_amount", "other: …") in words. */
export function reasonText(reason: string | null): string | null {
  if (!reason) return null;
  if (reason.startsWith("other: ")) return reason.slice(7);
  return REJECT_REASONS[reason] ?? reason;
}

/**
 * Charges worth showing for a work item: the ones it names, plus rejected charges on the load that nobody has
 * revised yet (so a rejected charge can be recovered from the same place). Newest first.
 */
export function chargesForItem(all: ChargeView[], named: readonly string[]): ChargeView[] {
  const revised = new Set(all.map((c) => c.revisesChargeId).filter(Boolean));
  return all
    .filter((c) => named.includes(c.id) || (c.status === "rejected" && !revised.has(c.id)))
    .sort((a, b) => b.changedAt.localeCompare(a.changedAt));
}

export const CHARGE_ACTIONS = ["approve", "reject", "withdraw", "void", "revise", "update"] as const;
export type ChargeAction = (typeof CHARGE_ACTIONS)[number];

const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/;
const UUID_V4 = /^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/;
/** Same shapes the API checks (ChargeRules): unit up to 12 digits and 2 decimals; quantity up to 9 and 3. */
const DECIMAL = /^\d{1,12}(\.\d{1,2})?$/;
const QUANTITY = /^\d{1,9}(\.\d{1,3})?$/;
const hasControl = (text: string) => /[\u0000-\u001f\u007f-\u009f]/.test(text);

export type ChargeForm = {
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
      if (!QUANTITY.test(form.quantity) || !DECIMAL.test(form.unitAmount)) return "invalid-charge";
      return text(form.description, 300, false) ? null : "invalid-charge";
  }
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
    "stale-terms": "The order's terms changed after this charge was entered. Revise the charge against the current terms.",
    "currency-mismatch": "The charge's currency doesn't match the order's billing currency.",
    "invalid-reason": "Give a reason (up to 300 characters; a sole-approver reason up to 200).",
    "invalid-charge": "Check the quantity, unit amount and description. Amounts use a dot for decimals, no commas.",
    "invalid-revision": "Only a rejected charge can be revised into a new one.",
    "possible-duplicate": "A charge like this already exists on the load. Check the list before entering it again.",
    "amount-too-large": "That amount is larger than FleetOps accepts.",
    "evidence-wrong-type": "The attached document can't be evidence for this kind of charge.",
    "not-allowed": "Your role can't do this.",
    "invalid-request": "The form was incomplete. Try again.",
    unavailable: "FleetOps couldn't save this just now. Nothing was changed; try again.",
  };
  return messages[code] ?? "The change was refused. The latest version is shown.";
}

/** What a person typed into a refused charge form survives for two minutes, in their own browser only. */
export const CHARGE_FORM_COOKIE = "fo_charge_form";
export type KeptChargeForm = Partial<Pick<ChargeForm, "reason" | "explanation" | "selfApprovalReason" | "quantity" | "unitAmount" | "description">> & {
  chargeId: string;
  action: string;
};

export function readKeptChargeForm(raw: string | undefined): KeptChargeForm | null {
  if (!raw) return null;
  try {
    const value = JSON.parse(raw) as KeptChargeForm;
    return typeof value?.chargeId === "string" && typeof value?.action === "string" ? value : null;
  } catch {
    return null;
  }
}
