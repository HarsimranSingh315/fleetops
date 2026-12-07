/**
 * The first workflow (WF-01, #81; ADR-0009): what the website shows about orders and loads, and the rules
 * for the new-order form. No server-only imports, so it can be unit tested. The API decides every
 * permission and checks every field again; these only shape the screens.
 */

export type StopView = { sequence: number; type: "pickup" | "delivery"; locationLabel: string };

/** WF-02: the load's current assignment; times are instants, shown in timeZone. */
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
};

export type LoadView = {
  loadId: string;
  status: string;
  orderId: string;
  orderReference: string;
  orderStatus: string;
  createdAt: string;
  stops: StopView[];
  assignment: AssignmentView | null;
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

/** Who may assign drivers and trucks (permission loads.assign, founder choice 6 Dec 2026). Shows the action only. */
export function mayAssign(roles: readonly string[]): boolean {
  return roles.some((role) => CREATORS.has(role));
}

/**
 * UX-06: a window in the organization's zone, the zone always shown. "May 4, 10:00–14:00 MDT" on one day,
 * "May 4, 22:00 MDT – May 5, 06:00 MDT" across days.
 */
export function formatWindow(start: string, end: string, timeZone: string): string {
  const part = (iso: string, options: Intl.DateTimeFormatOptions) =>
    new Intl.DateTimeFormat("en-CA", { timeZone, hourCycle: "h23", ...options }).format(new Date(iso));
  const day = (iso: string) => part(iso, { month: "short", day: "numeric" });
  const time = (iso: string) => part(iso, { hour: "2-digit", minute: "2-digit" });
  const zone = (iso: string) =>
    new Intl.DateTimeFormat("en-CA", { timeZone, timeZoneName: "short" })
      .formatToParts(new Date(iso))
      .find((p) => p.type === "timeZoneName")?.value ?? timeZone;
  if (day(start) === day(end) && zone(start) === zone(end)) {
    return `${day(start)}, ${time(start)}–${time(end)} ${zone(end)}`;
  }
  return `${day(start)}, ${time(start)} ${zone(start)} – ${day(end)}, ${time(end)} ${zone(end)}`;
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
