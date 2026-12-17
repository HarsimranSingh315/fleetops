/**
 * PB-02 Action Required workspace: the pure parts (no server or browser APIs), so they can be unit tested.
 * The API decides everything that matters (what each person sees, financial details, permitted actions, who can
 * take an item); this module only reads its answers and the URL, and turns them into words and links.
 */

export type Amount = { currency: string; approved: string; pending: string };

export type WorkItem = {
  id: string;
  kind: "PROBLEM" | "DOCUMENT" | "CHARGE" | "CUSTOMER";
  code: string;
  explanation: string;
  priority: "critical" | "high" | "normal";
  deliveredAt: string | null;
  blockerSince: string | null;
  ageBasis: string | null;
  ageHours: number;
  loadId: string;
  loadReference: string;
  responsibleRoles: string[];
  assignedMembershipId: string | null;
  permittedActions: string[];
  amounts: Amount[] | null;
  references: { problemId: string | null; problemStatus: string | null; documentType: string | null; chargeIds: string[] | null };
  responsibleMembershipId: string | null;
  responsibleBasis: string | null;
  namedPersonInactive: boolean;
  namedPersonCannotAct: boolean;
  assignmentVersion: number;
  customerName: string | null;
};

export type WorkPage = {
  page: number;
  size: number;
  total: number;
  items: WorkItem[];
  blocked: Amount[] | null;
  counts: Record<string, number>;
  financialDetails: boolean;
  views: Record<string, number>;
};

export type PersonName = { membershipId: string; displayName: string | null; active: boolean };
export type Candidate = { membershipId: string; displayName: string; roles: string[]; eligible: boolean; reason: string | null; current: boolean };
export type Eligible = { itemId: string; assignmentVersion: number; people: Candidate[] };
export type Ownership = {
  itemId: string;
  person: string | null;
  version: number;
  history: { version: number; person: string | null; change: string; reason: string | null; changedBy: string | null; changedAt: string }[];
};

// ---- The page's state, kept in the URL so search and filters survive opening an item and every action ----------

export const VIEWS = [
  { key: "mine", api: "MINE", label: "My work" },
  { key: "team", api: "TEAM", label: "Team queue" },
  { key: "unassigned", api: "UNASSIGNED", label: "Unassigned" },
  { key: "waiting", api: "WAITING", label: "Waiting on others" },
  { key: "all", api: "ALL", label: "All" },
] as const;
export type ViewKey = (typeof VIEWS)[number]["key"];

export const KINDS: Record<string, string> = { PROBLEM: "Problem", DOCUMENT: "Document", CHARGE: "Charge", CUSTOMER: "Customer" };
export const PRIORITIES: Record<string, string> = { critical: "Critical", high: "High", normal: "Normal" };
export const SORTS: Record<string, string> = { priority: "Priority, then oldest", age: "Oldest first", load: "Load" };
export const PAGE_SIZE = 25;

/** A reason the person typed survives a refused save for two minutes, in their own browser only (httpOnly cookie). */
export const REASON_COOKIE = "fo_work_reason";

export type WorkState = {
  view: ViewKey;
  q: string;
  kind: string;
  priority: string;
  currency: string;
  code: string;
  actionable: boolean;
  sort: string;
  page: number;
};

export const DEFAULT_STATE: WorkState = {
  view: "team",
  q: "",
  kind: "",
  priority: "",
  currency: "",
  code: "",
  actionable: false,
  sort: "priority",
  page: 0,
};

const ITEM_ID = /^[A-Z_]{3,40}:[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/;

export function isItemId(value: unknown): value is string {
  return typeof value === "string" && ITEM_ID.test(value);
}

/** Reads the page state from the URL. Anything unexpected falls back to the default (never passed on as typed). */
export function readState(params: Record<string, string | string[] | undefined>): WorkState {
  const one = (name: string) => {
    const value = params[name];
    return typeof value === "string" ? value.trim() : "";
  };
  const view = VIEWS.some((v) => v.key === one("view")) ? (one("view") as ViewKey) : DEFAULT_STATE.view;
  const q = one("q");
  // The API takes 2 to 100 characters without control characters; anything else is dropped here.
  // Same control characters as the API (Java isISOControl: U+0000–U+001F and U+007F–U+009F).
  const query = q.length >= 2 && q.length <= 100 && !/[\u0000-\u001f\u007f-\u009f]/.test(q) ? q : "";
  const page = /^\d{1,4}$/.test(one("page")) ? Number(one("page")) : 0;
  return {
    view,
    q: query,
    kind: one("kind") in KINDS ? one("kind") : "",
    priority: one("priority") in PRIORITIES ? one("priority") : "",
    currency: /^[A-Z]{3}$/.test(one("currency")) ? one("currency") : "",
    code: /^[A-Z_]{3,40}$/.test(one("code")) ? one("code") : "",
    actionable: one("actionable") === "1",
    sort: one("sort") in SORTS ? one("sort") : DEFAULT_STATE.sort,
    page,
  };
}

/** The URL query for this state (only values that differ from the defaults), plus extra keys such as item. */
export function stateQuery(state: WorkState, extra: Record<string, string | undefined> = {}): string {
  const query = new URLSearchParams();
  if (state.view !== DEFAULT_STATE.view) query.set("view", state.view);
  if (state.q) query.set("q", state.q);
  if (state.kind) query.set("kind", state.kind);
  if (state.priority) query.set("priority", state.priority);
  if (state.currency) query.set("currency", state.currency);
  if (state.code) query.set("code", state.code);
  if (state.actionable) query.set("actionable", "1");
  if (state.sort !== DEFAULT_STATE.sort) query.set("sort", state.sort);
  if (state.page > 0) query.set("page", String(state.page));
  for (const [key, value] of Object.entries(extra)) if (value) query.set(key, value);
  const text = query.toString();
  return text ? `?${text}` : "";
}

export function workHref(state: WorkState, extra: Record<string, string | undefined> = {}): string {
  return `/work${stateQuery(state, extra)}`;
}

/** The API query for this state. */
export function apiQuery(state: WorkState): string {
  const query = new URLSearchParams({
    page: String(state.page),
    size: String(PAGE_SIZE),
    sort: state.sort,
    view: VIEWS.find((v) => v.key === state.view)!.api,
  });
  if (state.q) query.set("q", state.q);
  if (state.kind) query.set("kind", state.kind);
  if (state.priority) query.set("priority", state.priority);
  if (state.currency) query.set("currency", state.currency);
  if (state.code) query.set("code", state.code);
  if (state.actionable) query.set("actionable", "true");
  return `/api/v1/work/action-required?${query}`;
}

/** Only these keys come back from a form's "back" field; everything else is dropped (no open redirect, no names). */
export function backQuery(raw: string): WorkState {
  const params: Record<string, string> = {};
  for (const [key, value] of new URLSearchParams(raw.startsWith("?") ? raw.slice(1) : raw)) params[key] = value;
  return readState(params);
}

// ---- Words -------------------------------------------------------------------------------------------------------

/** Short names for blocker codes (the API's explanation is shown in the panel). Unknown codes show as they are. */
export const BLOCKERS: Record<string, string> = {
  BILLING_HOLD: "Billing hold",
  PROBLEM_OPEN: "Open problem",
  PROBLEM: "Open problem",
  POD_MISSING: "POD missing",
  REQUIRED_DOCUMENT_MISSING: "Required document missing",
  CHARGE_EVIDENCE_MISSING: "Charge evidence missing",
  CURRENCY_MISMATCH: "Currency mismatch",
  ORDER_TERMS_REVIEW_REQUIRED: "Order terms need review",
  BILLING_CUSTOMER_MISSING: "No billing customer",
  LINE_HAUL_MISSING: "Line haul missing",
  CHARGES_PENDING: "Charges waiting for approval",
  BILLING_PROFILE_INCOMPLETE: "Customer profile incomplete",
  PAYMENT_TERMS_MISSING: "Payment terms missing",
  BILLING_CURRENCY_MISSING: "Billing currency missing",
  TERMS_DIFFER_FROM_PROFILE: "Terms differ from customer profile",
};

export const blockerName = (code: string) => BLOCKERS[code] ?? code.replaceAll("_", " ").toLowerCase();

export const ROLE_NAMES: Record<string, string> = {
  owner: "Owner",
  admin: "Admin",
  manager: "Manager",
  dispatcher: "Dispatch",
  support: "Support",
  accounting: "Accounting",
  driver: "Driver",
};

export const rolesText = (roles: string[]) => roles.map((r) => ROLE_NAMES[r] ?? r).join(", ");

/**
 * What resolves each permitted action, in words, and where in the website it can be done today. Only an action with
 * an href gets a button; the others are named as the next step with "not in the website yet", never as a fake button.
 */
export function nextStep(action: string, item: Pick<WorkItem, "loadId">): { label: string; href: string | null } {
  switch (action) {
    case "upload_pod":
      return { label: "Upload the POD", href: `/dispatch?pod=${item.loadId}#pod-panel` };
    case "upload_document":
      return { label: "Upload the required document", href: null };
    case "upload_receipt":
      return { label: "Upload the receipt", href: null };
    case "approve_charge":
      return { label: "Approve the charge", href: null };
    case "reject_charge":
      return { label: "Reject the charge", href: null };
    case "withdraw_charge":
      return { label: "Withdraw the charge", href: null };
    case "void_charge":
      return { label: "Void the charge", href: null };
    case "update_charge":
      return { label: "Add the charge's evidence", href: null };
    case "propose_charge":
      return { label: "Enter the line haul or a corrected charge", href: null };
    case "resolve_problem":
      return { label: "Resolve the problem", href: null };
    case "cancel_problem":
      return { label: "Cancel the problem", href: null };
    case "release_hold":
      return { label: "Release the billing hold", href: null };
    case "set_order_customer":
      return { label: "Set the order's billing customer", href: null };
    case "update_customer":
      return { label: "Complete the customer's billing profile", href: null };
    case "review_order_terms":
      return { label: "Review the order's terms", href: null };
    case "amend_order_terms":
      return { label: "Amend the order's terms", href: null };
    default:
      return { label: action.replaceAll("_", " "), href: null };
  }
}

/** "45 min", "5 h", "3 d 4 h". */
export function ageText(hours: number): string {
  if (!Number.isFinite(hours) || hours < 1) return "under 1 h";
  if (hours < 24) return `${Math.floor(hours)} h`;
  const days = Math.floor(hours / 24);
  const rest = Math.floor(hours % 24);
  return rest ? `${days} d ${rest} h` : `${days} d`;
}

/** A decimal string from the API with thousands separators, never through floating point: "2620.00" → "2,620.00". */
export function moneyText(amount: string, currency: string): string {
  const match = /^(-?)(\d+)(?:\.(\d+))?$/.exec(amount.trim());
  if (!match) return `${currency} ${amount}`;
  const [, sign = "", whole = "0", fraction = ""] = match;
  const grouped = whole.replace(/\B(?=(\d{3})+(?!\d))/g, ",");
  return `${currency} ${sign}${grouped}.${(fraction + "00").slice(0, Math.max(2, fraction.length))}`;
}

export const isZero = (amount: string) => /^-?0+(\.0+)?$/.test(amount.trim());

// ---- Ownership: what the person can do with an item, and why not ---------------------------------------------------

export type OwnershipChoice = { allowed: true } | { allowed: false; why: string };

/**
 * Claim, give back and assign, from the API's own answers: the person's effective permissions from /me and the item's
 * permittedActions and assignment. The API checks again on every request; this only decides what to offer and explains
 * what isn't offered.
 */
export function ownershipChoices(
  item: Pick<WorkItem, "assignedMembershipId" | "permittedActions" | "responsibleBasis">,
  me: { membershipId: string; permissions: readonly string[]; active: boolean },
  assigneeName: string | null,
): { claim: OwnershipChoice; giveBack: OwnershipChoice; assign: OwnershipChoice } {
  const readOnly = !me.active ? "This organization is suspended: you can view work but not change it." : null;
  const mine = item.assignedMembershipId === me.membershipId;
  const someoneElse = item.assignedMembershipId !== null && !mine;
  const claim: OwnershipChoice = readOnly
    ? { allowed: false, why: readOnly }
    : !me.permissions.includes("work.claim")
      ? { allowed: false, why: "Your role can't claim work." }
      : mine
        ? { allowed: false, why: "You already have this item." }
        : someoneElse
          ? { allowed: false, why: `${assigneeName ?? "Someone else"} has this item. Someone who assigns work and can see this item can reassign it.` }
          : item.permittedActions.length === 0
            ? { allowed: false, why: "Your role can't resolve this blocker, so you can't claim it." }
            : { allowed: true };
  const giveBack: OwnershipChoice = readOnly
    ? { allowed: false, why: readOnly }
    : mine
      ? item.responsibleBasis === "problem_responsible"
        ? { allowed: false, why: "You're responsible through the problem itself; change the problem's responsible person." }
        : { allowed: true }
      : { allowed: false, why: "Only the person who has this item can give it back." };
  const assign: OwnershipChoice = readOnly
    ? { allowed: false, why: readOnly }
    : me.permissions.includes("work.assign")
      ? { allowed: true }
      : { allowed: false, why: "Your role can't assign work to other people." };
  return { claim, giveBack, assign };
}

/** Plain messages for the API's refusal codes on work actions (same meaning as the API's own details). */
export function workErrorMessage(code: string): string {
  const messages: Record<string, string> = {
    "stale-version": "Someone else changed this item while you were looking. The latest version is shown; check it and try again.",
    "already-assigned": "Someone else took this item just before you. The latest version is shown.",
    "already-yours": "This item is already yours.",
    "not-yours": "Only the person who has this item can give it back.",
    "not-assigned": "Nobody has this item any more.",
    "not-found": "This item isn't in the list any more. It may have been resolved.",
    "cannot-act": "Your role can't resolve this blocker, so you can't claim it.",
    "assignee-cannot-act": "That person's role can't resolve this item. Choose someone who can.",
    "invalid-person": "Choose an active member of this organization.",
    "invalid-reason": "Write a short reason (up to 300 characters).",
    "change-problem-responsible": "You're responsible through the problem itself. Change the problem's responsible person instead.",
    "not-allowed": "You can't do this in this organization.",
    "organization-suspended": "This organization is suspended: you can view work but not change it.",
    "invalid-request": "The form was incomplete. Try again.",
    unavailable: "FleetOps couldn't save this just now. Nothing was changed; try again.",
  };
  return messages[code] ?? "The change was refused. The latest version is shown.";
}

export const ELIGIBILITY_REASONS: Record<string, string> = {
  "cannot-see": "can't see this item",
  "set-this-hold": "set this hold, so can't release it",
  "cannot-act": "role can't resolve this item",
};
