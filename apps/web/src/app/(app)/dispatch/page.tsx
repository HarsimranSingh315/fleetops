import Link from "next/link";
import { redirect } from "next/navigation";

import { fleetopsOf, getAuth } from "@/lib/auth";
import { randomUUID } from "node:crypto";

import {
  deliveryErrorMessage,
  type LoadView,
  mayAssign,
  mayCreateOrders,
  mayDispatch,
  nextEventLabel,
  STOP_NAMES,
  statusName,
} from "@/lib/dispatch";
import { type ApiResult, callApi, NotSignedIn } from "@/lib/fleetops-api";
import { getMe } from "@/lib/me";

import { AssignPanel } from "./assign-panel";
import { EventPanel } from "./event-panel";

// Personal data: never cached.
export const dynamic = "force-dynamic";

export const metadata = { title: "Dispatch board · FleetOps" };

/**
 * The dispatch board (FND-18 frame, WF-01 #81 content): the selected organization's loads, newest first,
 * each with its order reference, status and stops in sequence. Also the other states a person can be in:
 * no FleetOps account, sign-in refused, API down, no organization selected, no permission, no loads yet.
 * WF-02 (#87): each load shows its assignment, or "Unassigned" with an "Assign resources" action that opens
 * the side panel (?assign=<load id>).
 */
export default async function DispatchBoardPage({
  searchParams,
}: {
  searchParams: Promise<{
    created?: string;
    assigned?: string;
    assign?: string;
    start?: string;
    end?: string;
    error?: string;
    event?: string;
    done?: string;
    deliveryError?: string;
  }>;
}) {
  const auth = getAuth();
  if (!auth) {
    return (
      <>
        <h1 className="page-title">Dispatch board</h1>
        <p className="mt-2 text-muted">Sign-in isn&apos;t set up in this environment yet.</p>
      </>
    );
  }
  const session = await auth.client.getSession();
  if (!session) {
    redirect("/auth/login?returnTo=/dispatch");
  }
  let result;
  try {
    result = await getMe();
  } catch (e) {
    if (e instanceof NotSignedIn) redirect("/auth/login?returnTo=/dispatch");
    throw e;
  }
  const selectedId = fleetopsOf(session).organizationId ?? null;
  const { created, assigned, assign, start, end, error, event, done, deliveryError } = await searchParams;
  const membership = result.kind === "ok" ? result.data.memberships.find((m) => m.organizationId === selectedId) : undefined;
  const mayCreate = membership !== undefined && membership.organizationStatus === "active" && mayCreateOrders(membership.roles);
  const mayAssignHere = membership !== undefined && membership.organizationStatus === "active" && mayAssign(membership.roles);
  const mayDispatchHere = membership !== undefined && membership.organizationStatus === "active" && mayDispatch(membership.roles);
  let loads: ApiResult<LoadView[]> | null = null;
  if (membership) {
    try {
      loads = await callApi<LoadView[]>("/api/v1/loads");
    } catch (e) {
      if (e instanceof NotSignedIn) redirect("/auth/login?returnTo=/dispatch");
      throw e;
    }
  }

  // WF-02: the side panel, for a planned, unassigned load of this board, when the person may assign.
  const panelLoad =
    mayAssignHere && assign && loads?.kind === "ok"
      ? loads.data.find((l) => l.loadId === assign && l.status === "planned" && !l.assignment)
      : undefined;

  // WF-03: the stop-event panel, for a load of this board that has a next event, when the person may record it.
  const eventLoad = mayDispatchHere && event && loads?.kind === "ok" ? loads.data.find((l) => l.loadId === event && l.nextEvent) : undefined;

  let body: React.ReactNode;
  if (result.kind === "no-access") {
    body = (
      <p className="mt-4 max-w-prose" data-testid="no-access">
        You&apos;re signed in, but you don&apos;t have a FleetOps account yet. Ask your company&apos;s administrator for an
        invitation.
      </p>
    );
  } else if (result.kind === "refused") {
    body = (
      <p className="mt-4 max-w-prose" role="alert">
        FleetOps couldn&apos;t confirm your sign-in. Sign out and sign in again.
      </p>
    );
  } else if (result.kind !== "ok") {
    body = (
      <p className="mt-4 max-w-prose" role="status">
        FleetOps can&apos;t load the board right now. Try again in a minute.
      </p>
    );
  } else if (!membership) {
    body = (
      <div className="empty-state mt-6" data-testid="board-no-organization">
        <h2 className="text-lg font-semibold">Choose an organization</h2>
        <p className="mt-1 text-muted">
          The board shows one organization&apos;s loads. Choose it at the top of the page, or on your{" "}
          <Link href="/account" className="underline underline-offset-4">
            Account
          </Link>{" "}
          page.
        </p>
      </div>
    );
  } else if (loads === null || loads.kind === "no-access") {
    body = (
      <p className="mt-4 max-w-prose" role="status" data-testid="board-not-allowed">
        You can&apos;t see the dispatch board in this organization. Ask an owner or administrator.
      </p>
    );
  } else if (loads.kind !== "ok") {
    body = (
      <p className="mt-4 max-w-prose" role="status">
        FleetOps can&apos;t load the board right now. Try again in a minute.
      </p>
    );
  } else if (loads.data.length === 0) {
    body = (
      <div className="empty-state mt-6" data-testid="board-empty">
        <h2 className="text-lg font-semibold">No loads yet</h2>
        <p className="mt-1 text-muted">
          {mayCreate ? "Create an order and its load shows here, with its pickup and delivery stops." :
            "Loads for this organization will show here, with their pickup and delivery stops."}
        </p>
      </div>
    );
  } else {
    body = (
      <table className="board-table mt-6" data-testid="board-table">
        <caption className="sr-only">Loads, newest first</caption>
        <thead>
          <tr>
            <th scope="col">Order</th>
            <th scope="col">Load</th>
            <th scope="col">Stops</th>
            <th scope="col">Assignment</th>
            <th scope="col">Next step</th>
          </tr>
        </thead>
        <tbody>
          {loads.data.map((load) => (
            <tr key={load.loadId} data-testid="board-row">
              <th scope="row" className="font-semibold">
                {load.orderReference}
              </th>
              <td>
                <span className="status-badge" data-status={load.status}>
                  {statusName(load.status)}
                </span>
              </td>
              <td>
                <ol className="stop-list">
                  {load.stops.map((stop) => (
                    <li key={stop.sequence}>
                      <span className="text-muted">
                        {stop.sequence}. {STOP_NAMES[stop.type] ?? stop.type}:
                      </span>{" "}
                      {stop.locationLabel}
                      {stop.arrived ? (
                        <div className="text-muted" data-testid="stop-arrived">
                          Arrived {stop.arrived}
                        </div>
                      ) : null}
                      {stop.departed ? (
                        <div className="text-muted" data-testid="stop-departed">
                          Departed {stop.departed}
                        </div>
                      ) : null}
                    </li>
                  ))}
                </ol>
              </td>
              <td data-testid="board-assignment">
                {load.assignment ? (
                  <>
                    <span className="status-badge" data-status="assigned">
                      {load.assignment.status === "active" ? "Dispatched" : "Assigned"}
                    </span>
                    <ul className="stop-list mt-1">
                      <li>
                        <span className="text-muted">Driver:</span> {load.assignment.driverName}
                      </li>
                      <li>
                        <span className="text-muted">Truck:</span> {load.assignment.truckUnitNumber}
                      </li>
                      <li data-testid="assignment-window">{load.assignment.window}</li>
                    </ul>
                  </>
                ) : (
                  <>
                    <span className="status-badge" data-status="unassigned">
                      Unassigned
                    </span>
                    {mayAssignHere ? (
                      <div className="mt-1">
                        <Link
                          href={`/dispatch?${new URLSearchParams({ assign: load.loadId })}#assign-panel`}
                          className="underline underline-offset-4"
                          aria-label={`Assign resources to ${load.orderReference}`}
                        >
                          Assign resources
                        </Link>
                      </div>
                    ) : null}
                  </>
                )}
              </td>
              <td data-testid="board-next-step">
                {load.status === "planned" && load.assignment && mayDispatchHere ? (
                  <form method="post" action="/api/session/loads/dispatch">
                    <input type="hidden" name="idempotencyKey" value={randomUUID()} />
                    <input type="hidden" name="loadId" value={load.loadId} />
                    <button type="submit" className="button-secondary" aria-label={`Dispatch ${load.orderReference}`}>
                      Dispatch
                    </button>
                  </form>
                ) : load.nextEvent && mayDispatchHere ? (
                  <Link
                    href={`/dispatch?${new URLSearchParams({ event: load.loadId })}#event-panel`}
                    className="underline underline-offset-4"
                    aria-label={`${nextEventLabel(load.nextEvent)}: ${load.orderReference}`}
                  >
                    {nextEventLabel(load.nextEvent)}
                  </Link>
                ) : load.status === "delivered" ? (
                  <span className="text-muted">Delivered</span>
                ) : (
                  <span className="text-muted">—</span>
                )}
              </td>
            </tr>
          ))}
        </tbody>
      </table>
    );
  }

  return (
    <>
      <div className="flex flex-wrap items-center justify-between gap-3">
        <h1 className="page-title">Dispatch board</h1>
        {mayCreate ? (
          <Link href="/dispatch/new" className="button-primary">
            New order
          </Link>
        ) : null}
      </div>
      {done ? (
        <p role="status" data-testid="delivery-saved" className="notice mt-4">
          {done === "dispatched" ? "Load dispatched." : done === "arrived" ? "Arrival recorded." : "Departure recorded."}
        </p>
      ) : null}
      {deliveryError && !eventLoad ? (
        <p role="alert" data-testid="delivery-error" className="alert mt-4">
          {deliveryErrorMessage(deliveryError)}
        </p>
      ) : null}
      {assigned === "1" ? (
        <p role="status" data-testid="assignment-saved" className="notice mt-4">
          Assignment saved. The load stays Planned until it is dispatched.
        </p>
      ) : null}
      {created === "1" ? (
        <p role="status" data-testid="order-created" className="notice mt-4">
          Order saved. Its load is on the board.
        </p>
      ) : null}
      {panelLoad ? <AssignPanel load={panelLoad} start={start} end={end} error={error} /> : null}
      {eventLoad ? <EventPanel load={eventLoad} error={deliveryError} /> : null}
      {body}
    </>
  );
}
