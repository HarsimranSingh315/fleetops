import { randomUUID } from "node:crypto";

import Link from "next/link";
import { redirect } from "next/navigation";

import { fleetopsOf, getAuth } from "@/lib/auth";
import { MAX_LOCATION, MAX_REFERENCE, mayCreateOrders, orderErrorMessage } from "@/lib/dispatch";
import { NotSignedIn } from "@/lib/fleetops-api";
import { getMe } from "@/lib/me";

// Personal data: never cached. A fresh idempotency key per form shown.
export const dynamic = "force-dynamic";

export const metadata = { title: "New order · FleetOps" };

const field = "mt-1 w-full rounded border border-rule bg-surface px-2 py-1";

/**
 * New order (WF-01, #81): the order's reference, and its load's pickup and delivery. One save creates the
 * confirmed order, its planned load and both stops (ADR-0009). The form carries an idempotency key, so a
 * double click or a resent form is one order (CR-14).
 */
export default async function NewOrderPage({ searchParams }: { searchParams: Promise<{ error?: string }> }) {
  const auth = getAuth();
  if (!auth) {
    return (
      <>
        <h1 className="page-title">New order</h1>
        <p className="mt-2 text-muted">Sign-in isn&apos;t set up in this environment yet.</p>
      </>
    );
  }
  const session = await auth.client.getSession();
  if (!session) {
    redirect("/auth/login?returnTo=/dispatch/new");
  }
  let result;
  try {
    result = await getMe();
  } catch (e) {
    if (e instanceof NotSignedIn) redirect("/auth/login?returnTo=/dispatch/new");
    throw e;
  }
  const selectedId = fleetopsOf(session).organizationId ?? null;
  const membership = result.kind === "ok" ? result.data.memberships.find((m) => m.organizationId === selectedId) : undefined;
  const { error } = await searchParams;

  if (!membership || membership.organizationStatus !== "active" || !mayCreateOrders(membership.roles)) {
    return (
      <>
        <h1 className="page-title">New order</h1>
        <p className="mt-4 max-w-prose" role="status" data-testid="new-order-not-allowed">
          {!membership
            ? "Choose an organization first, at the top of the page."
            : membership.organizationStatus !== "active"
              ? "This organization is suspended. You can view, but not change anything."
              : "You can't create orders in this organization. Ask an owner or administrator."}
        </p>
        <p className="mt-4">
          <Link href="/dispatch" className="underline underline-offset-4">
            Back to the dispatch board
          </Link>
        </p>
      </>
    );
  }

  return (
    <>
      <h1 className="page-title">New order</h1>
      <p className="mt-1 max-w-prose text-muted">
        Saving creates the order and its load, with the pickup and the delivery. Use synthetic test data only.
      </p>
      {error ? (
        <p role="alert" data-testid="new-order-error" className="alert mt-4 max-w-xl">
          {orderErrorMessage(error)}
        </p>
      ) : null}
      <form method="post" action="/api/session/orders/create" className="mt-6 max-w-xl space-y-6">
        <input type="hidden" name="idempotencyKey" value={randomUUID()} />
        <div>
          <label htmlFor="reference" className="block text-sm font-medium">
            Order reference
          </label>
          <p id="reference-help" className="text-sm text-muted">
            The customer&apos;s or your own reference, up to {MAX_REFERENCE} characters. It must be new.
          </p>
          <input
            id="reference"
            name="reference"
            required
            maxLength={MAX_REFERENCE}
            autoComplete="off"
            aria-describedby="reference-help"
            className={field}
          />
        </div>
        <fieldset className="rounded border border-rule bg-surface p-4">
          <legend className="px-1 text-sm font-semibold">Stops</legend>
          <div>
            <label htmlFor="pickup" className="block text-sm font-medium">
              1. Pickup location
            </label>
            <input id="pickup" name="pickup" required maxLength={MAX_LOCATION} autoComplete="off" className={field} />
          </div>
          <div className="mt-4">
            <label htmlFor="delivery" className="block text-sm font-medium">
              2. Delivery location
            </label>
            <input id="delivery" name="delivery" required maxLength={MAX_LOCATION} autoComplete="off" className={field} />
          </div>
        </fieldset>
        <div className="flex flex-wrap gap-3">
          <button type="submit" className="button-primary">
            Save order
          </button>
          <Link href="/dispatch" className="button-secondary">
            Cancel
          </Link>
        </div>
      </form>
    </>
  );
}
