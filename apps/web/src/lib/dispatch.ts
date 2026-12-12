/**
 * The first workflow (WF-01, #81; ADR-0009): what the website shows about orders and loads, and the rules
 * for the new-order form. No server-only imports, so it can be unit tested. The API decides every
 * permission and checks every field again; these only shape the screens.
 */

/** A stop. WF-03: arrived and departed are the API's text, for example "Dec 10, 08:15 (UTC-06:00)", or null. */
export type StopView = {
  stopId: string;
  sequence: number;
  type: "pickup" | "delivery";
  locationLabel: string;
  arrivedAt: string | null;
  arrived: string | null;
  departedAt: string | null;
  departed: string | null;
  /** #95: the time is before or after the assignment window (a warning; the event is saved). */
  arrivedOutsideWindow: boolean;
  departedOutsideWindow: boolean;
};

/**
 * WF-03: the event the office can record next on a dispatched or in-transit load (decided by the API).
 * #95: `suggestedLocal` is the time to fill in ("2026-12-12T00:10", now in the organization's zone),
 * computed by the API so the website never converts time zones.
 */
export type NextEventView = {
  stopId: string;
  sequence: number;
  stopType: "pickup" | "delivery";
  eventType: "arrived" | "departed";
  suggestedLocal: string;
};

/**
 * WF-02: the load's current assignment. start and end are instants. What people see is `window`, made by the
 * API from the same time-zone rules it used to read the entered times, with an explicit UTC offset, for
 * example "May 4, 10:00–14:00 (UTC-06:00)". The website never converts time zones itself (#89): runtimes
 * carry different copies of the rules, and Alberta Time (ABT) is UTC-06:00 all year since November 2026.
 */
export type AssignmentView = {
  assignmentId: string;
  status: string;
  driverId: string;
  driverName: string;
  truckId: string;
  truckUnitNumber: string;
  start: string;
  end: string;
  timeZone: string;
  startLocal: string;
  endLocal: string;
  startOffset: string;
  endOffset: string;
  window: string;
  /** #95: the end of the window as text ("Dec 30, 23:25 (UTC-06:00)"), made by the API. */
  heldUntil: string;
};

/**
 * #95: what the assignment badge says. After delivery the driver and truck stay booked until the window ends
 * (the release rule is still open, #94), so the badge says "Booking held", not "Dispatched".
 */
export function assignmentStatusName(assignmentStatus: string, loadStatus: string): string {
  if (loadStatus === "delivered") return "Booking held";
  return assignmentStatus === "active" ? "Dispatched" : "Assigned";
}

/** #95: whether the event just recorded on this stop is outside the assignment window. */
export function recordedOutsideWindow(load: Pick<LoadView, "stops">, stopId: string, type: "arrived" | "departed"): boolean {
  const stop = load.stops.find((s) => s.stopId === stopId);
  if (!stop) return false;
  return type === "arrived" ? stop.arrivedOutsideWindow : stop.departedOutsideWindow;
}

export type LoadView = {
  loadId: string;
  status: string;
  orderId: string;
  orderReference: string;
  orderStatus: string;
  createdAt: string;
  stops: StopView[];
  assignment: AssignmentView | null;
  nextEvent: NextEventView | null;
};

/** WF-02: a driver or truck in the assignment panel. */
export type ResourceView = { id: string; name: string; status: "available" | "busy" | "out_of_service"; reason: string | null };

export type Availability = { timeZone: string; start: string; end: string; drivers: ResourceView[]; trucks: ResourceView[] };

export const RESOURCE_STATUS_NAMES: Record<ResourceView["status"], string> = {
  available: "Available",
  busy: "Busy",
  out_of_service: "Out of service",
};

/** Who may create orders (permission orders.create, founder choice 6 Dec 2026). Used only to show the button. */
const CREATORS = new Set(["owner", "admin", "dispatcher"]);

export function mayCreateOrders(roles: readonly string[]): boolean {
  return roles.some((role) => CREATORS.has(role));
}

/** WF-03: who may dispatch and record stop events (permission loads.dispatch: the same roles). Shows the actions only. */
export function mayDispatch(roles: readonly string[]): boolean {
  return roles.some((role) => CREATORS.has(role));
}

/** "Record arrival at stop 1 (pickup)" for the next-event action. */
export function nextEventLabel(next: NextEventView): string {
  const what = next.eventType === "arrived" ? "Record arrival at" : "Record departure from";
  return `${what} stop ${next.sequence} (${STOP_NAMES[next.stopType].toLowerCase()})`;
}

const DELIVERY_ERRORS: Record<string, string> = {
  "not-assigned": "Assign a driver and a truck before dispatching.",
  "invalid-transition": "This load's status changed. Check the board.",
  "event-out-of-order": "That isn't the next stop event. Check the board.",
  "invalid-time": "Enter the date and time it happened.",
  "time-skipped": "That time doesn't exist on that day because the clocks change. Pick another time.",
  "time-in-future": "That time is in the future. Record events after they happen.",
  "time-before-previous": "That time is earlier than this load's previous event.",
  "not-allowed": "You can't dispatch loads in this organization. Ask an owner or administrator.",
  "not-found": "That load isn't on this organization's board.",
  "organization-suspended": "This organization is suspended. You can view, but not change anything. Contact FleetOps.",
  "request-in-progress": "This is still being saved. Check the board in a moment.",
};

export function deliveryErrorMessage(code: string): string {
  return DELIVERY_ERRORS[code] ?? "That couldn't be saved. Try again in a minute.";
}

/** Who may assign drivers and trucks (permission loads.assign, founder choice 6 Dec 2026). Shows the action only. */
export function mayAssign(roles: readonly string[]): boolean {
  return roles.some((role) => CREATORS.has(role));
}

/** A local date-time as typed in a datetime-local field, for example 2027-05-04T10:00. */
export const LOCAL_DATE_TIME = /^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}$/;

const ASSIGNMENT_ERRORS: Record<string, string> = {
  "invalid-window": "Enter a start and an end. The end must be after the start, at most 14 days later.",
  "time-skipped": "That time doesn't exist on that day because the clocks change. Pick another time.",
  "invalid-resource": "Choose an available driver and truck from the list.",
  "resource-unavailable": "The driver or truck was booked in that window. Check availability again.",
  "already-assigned": "This load already has a driver and a truck.",
  "not-allowed": "You can't assign drivers and trucks in this organization. Ask an owner or administrator.",
  "not-found": "That load isn't on this organization's board.",
  "organization-suspended": "This organization is suspended. You can view, but not change anything. Contact FleetOps.",
  "request-in-progress": "This assignment is still being saved. Check the board in a moment.",
};

export function assignmentErrorMessage(code: string): string {
  return ASSIGNMENT_ERRORS[code] ?? "The assignment couldn't be saved. Try again in a minute.";
}

const STATUS_NAMES: Record<string, string> = {
  planned: "Planned",
  dispatched: "Dispatched",
  in_transit: "In transit",
  delivered: "Delivered",
  confirmed: "Confirmed",
};

export function statusName(status: string): string {
  return STATUS_NAMES[status] ?? status;
}

export const STOP_NAMES: Record<StopView["type"], string> = { pickup: "Pickup", delivery: "Delivery" };

export const MAX_REFERENCE = 40;
export const MAX_LOCATION = 80;

/** The new-order form's fields, checked like the API checks them. Returns the request body or an error code. */
export function orderFromForm(form: { reference: string; pickup: string; delivery: string }):
  | { ok: true; body: { reference: string; stops: { type: "pickup" | "delivery"; locationLabel: string }[] } }
  | { ok: false; code: "invalid-reference" | "invalid-location" } {
  const reference = form.reference.trim();
  const pickup = form.pickup.trim();
  const delivery = form.delivery.trim();
  const control = /[\u0000-\u001f\u007f-\u009f]/;
  if (!reference || reference.length > MAX_REFERENCE || control.test(reference)) {
    return { ok: false, code: "invalid-reference" };
  }
  for (const label of [pickup, delivery]) {
    if (!label || label.length > MAX_LOCATION || control.test(label)) {
      return { ok: false, code: "invalid-location" };
    }
  }
  return {
    ok: true,
    body: {
      reference,
      stops: [
        { type: "pickup", locationLabel: pickup },
        { type: "delivery", locationLabel: delivery },
      ],
    },
  };
}

/** What the person reads when the order can't be saved. Unknown codes get a general message. */
const ORDER_ERRORS: Record<string, string> = {
  "invalid-reference": "Enter an order reference of 1 to 40 characters.",
  "invalid-location": "Enter a pickup and a delivery location, each up to 80 characters.",
  "invalid-stops": "A load needs a pickup first and a delivery last.",
  "reference-taken": "An order with this reference already exists. Use another reference.",
  "not-allowed": "You can't create orders in this organization. Ask an owner or administrator.",
  "organization-suspended": "This organization is suspended. You can view, but not change anything. Contact FleetOps.",
  "organization-required": "Choose an organization first.",
  "request-in-progress": "This order is still being saved. Check the board in a moment.",
};

export function orderErrorMessage(code: string): string {
  return ORDER_ERRORS[code] ?? "The order couldn't be saved. Try again in a minute.";
}

/** WF-03 slice B (#91): a stored document, as the API lists it. `uploaded` is shown as given (FleetOps' time). */
export type DocumentView = {
  documentId: string;
  loadId: string;
  documentType: "pod";
  version: number;
  fileName: string;
  contentType: "application/pdf" | "image/jpeg" | "image/png";
  sizeBytes: number;
  uploaded: string;
};

/** DOC-01: at most 20 MB. The API checks this again, and checks the type from the file's content. */
export const MAX_DOCUMENT_BYTES = 20 * 1024 * 1024;

/** What the file chooser offers. A hint only: the API reads the real type from the content. */
export const DOCUMENT_ACCEPT = ".pdf,.jpg,.jpeg,.png,application/pdf,image/jpeg,image/png";

/** The latest POD per load, from the API's list. */
export function podsByLoad(pods: readonly DocumentView[]): Map<string, DocumentView> {
  const byLoad = new Map<string, DocumentView>();
  for (const pod of pods) {
    const known = byLoad.get(pod.loadId);
    if (!known || pod.version > known.version) byLoad.set(pod.loadId, pod);
  }
  return byLoad;
}

/** "PDF, 240 KB" — the size in whole KB (at least 1) or MB with one decimal. */
export function describeDocument(document: Pick<DocumentView, "contentType" | "sizeBytes">): string {
  const kind = document.contentType === "application/pdf" ? "PDF" : document.contentType === "image/png" ? "PNG" : "JPEG";
  const size =
    document.sizeBytes >= 1024 * 1024
      ? `${(document.sizeBytes / (1024 * 1024)).toFixed(1)} MB`
      : `${Math.max(1, Math.round(document.sizeBytes / 1024))} KB`;
  return `${kind}, ${size}`;
}

const DOCUMENT_ERRORS: Record<string, string> = {
  "no-file": "Choose a file to upload.",
  "file-too-large": "The file is over 20 MB. Scan it at a lower resolution, or as a PDF.",
  "file-type": "Upload a PDF, JPEG or PNG file.",
  "blocked-by-scan": "The virus scan blocked this file. It wasn't saved. Ask the sender for a clean copy.",
  "scanner-unavailable": "Files can't be checked for viruses right now, so nothing was saved. Try again in a few minutes.",
  "not-delivered": "Add proof of delivery after the load is delivered.",
  "not-allowed": "You can't add documents in this organization. Ask an owner or administrator.",
  "not-found": "That load isn't on this organization's board.",
  "organization-suspended": "This organization is suspended. You can view, but not change anything. Contact FleetOps.",
  "request-in-progress": "This file is still being saved. Check the board in a moment.",
  "IDEMPOTENCY_KEY_REUSED": "That form was already used for another file. Open the panel again and choose the file.",
};

export function documentErrorMessage(code: string): string {
  return DOCUMENT_ERRORS[code] ?? "The file couldn't be saved. Try again in a minute.";
}
