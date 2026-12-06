/**
 * The first workflow (WF-01, #81; ADR-0009): what the website shows about orders and loads, and the rules
 * for the new-order form. No server-only imports, so it can be unit tested. The API decides every
 * permission and checks every field again; these only shape the screens.
 */

export type StopView = { sequence: number; type: "pickup" | "delivery"; locationLabel: string };

export type LoadView = {
  loadId: string;
  status: string;
  orderId: string;
  orderReference: string;
  orderStatus: string;
  createdAt: string;
  stops: StopView[];
};

/** Who may create orders (permission orders.create, founder choice 6 Dec 2026). Used only to show the button. */
const CREATORS = new Set(["owner", "admin", "dispatcher"]);

export function mayCreateOrders(roles: readonly string[]): boolean {
  return roles.some((role) => CREATORS.has(role));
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
