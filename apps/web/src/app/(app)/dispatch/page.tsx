import Link from "next/link";
import { redirect } from "next/navigation";

import { fleetopsOf, getAuth } from "@/lib/auth";
import { randomUUID } from "node:crypto";

import {
  assignmentStatusName,
  deliveryErrorMessage,
  describeDocument,
  type DocumentView,
  type LoadView,
  mayAssign,
  mayCreateOrders,
  mayDispatch,
  nextEventLabel,
  podsByLoad,
  STOP_NAMES,
  statusName,
} from "@/lib/dispatch";
import { type ApiResult, callApi, NotSignedIn } from "@/lib/fleetops-api";
import { getMe } from "@/lib/me";

import { AssignPanel } from "./assign-panel";
import { EventPanel } from "./event-panel";
import { PodPanel } from "./pod-panel";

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
    pod?: string;
    podError?: string;
    warn?: string;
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
  const { created, assigned, assign, start, end, error, event, done, deliveryError, pod, podError, warn } = await searchParams;
  const membership = result.kind === "ok" ? result.data.memberships.find((m) => m.organizationId === selectedId) : undefined;
  const mayCreate = membership !== undefined && membership.organizationStatus === "active" && mayCreateOrders(membership.roles);
  const mayAssignHere = membership !== undefined && membership.organizationStatus === "active" && mayAssign(membership.roles);
  const mayDispatchHere = membership !== undefined && membership.organizationStatus === "active" && mayDispatch(membership.roles);
  // PB-02b.1: every load's charges stay reachable from the board (the API decides again on the charge page).
  const mayReadCharges = membership?.permissions.includes("charges.read") ?? false;
  let loads: ApiResult<LoadView[]> | null = null;
  let pods: ApiResult<DocumentView[]> | null = null;
  if (membership) {
    try {
      loads = await callApi<LoadView[]>("/api/v1/loads");
      // WF-03 slice B: the latest POD of each load, from the documents module (its own list, merged here).
      pods = loads.kind === "ok" ? await callApi<DocumentView[]>("/api/v1/documents/pods") : null;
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

  const podByLoad = pods?.kind === "ok" ? podsByLoad(pods.data) : null;

  // WF-03 slice B: the POD panel, for a delivered load of this board, when the person may add it.
  const podLoad = mayDispatchHere && pod && loads?.kind === "ok" ? loads.data.find((l) => l.loadId === pod && l.status === "delivered") : undefined;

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
                {mayReadCharges ? (
                  <Link
                    href={`/charges/${load.loadId}`}
                    className="mt-1 block text-sm text-link underline"
                    aria-label={`Charges on ${load.orderReference}`}
                    data-testid="board-charges"
                  >
                    Charges
                  </Link>
                ) : null}
                <Link
                  href={`/problems/${load.loadId}`}
                  className="mt-1 block text-sm text-link underline"
                  aria-label={`Problems on ${load.orderReference}`}
                  data-testid="board-problems"
                >
                  Problems
                </Link>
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
                          {stop.arrivedOutsideWindow ? <OutsideWindow /> : null}
                        </div>
                      ) : null}
                      {stop.departed ? (
                        <div className="text-muted" data-testid="stop-departed">
                          Departed {stop.departed}
                          {stop.departedOutsideWindow ? <OutsideWindow /> : null}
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
                      {assignmentStatusName(load.assignment.status, load.status)}
                    </span>
                    <ul className="stop-list mt-1">
                      <li>
                        <span className="text-muted">Driver:</span> {load.assignment.driverName}
                      </li>
                      <li>
                        <span className="text-muted">Truck:</span> {load.assignment.truckUnitNumber}
                      </li>
                      <li data-testid="assignment-window">{load.assignment.window}</li>
                      {load.status === "delivered" ? (
                        <li className="text-muted" data-testid="assignment-held">
                          Delivered. Driver and truck stay booked until {load.assignment.heldUntil}.
                        </li>
                      ) : null}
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
                  <PodStatus
                    load={load}
                    pod={podByLoad?.get(load.loadId)}
                    known={podByLoad !== null}
                    mayAdd={mayDispatchHere}
                  />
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
          {done === "dispatched"
            ? "Load dispatched."
            : done === "arrived"
              ? "Arrival recorded."
              : done === "pod"
                ? "Proof of delivery saved. It passed the virus scan."
                : "Departure recorded."}
          {warn === "outside-window" ? (
            <span data-testid="outside-window-warning">
              {" "}
              Note: this time is outside the driver and truck assignment window. Check the time, or the window.
            </span>
          ) : null}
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
      {podLoad ? <PodPanel load={podLoad} pod={podByLoad?.get(podLoad.loadId)} error={podError} /> : null}
      {body}
    </>
  );
}

/**
 * WF-03 slice B (DOC-05, POD only): a delivered load shows whether its POD is in, with a download link, and,
 * for the people who may add one, an action to add it (or a new version).
 */
function PodStatus({ load, pod, known, mayAdd }: { load: LoadView; pod?: DocumentView; known: boolean; mayAdd: boolean }) {
  const add = (label: string, aria: string) =>
    mayAdd ? (
      <div className="mt-1">
        <Link href={`/dispatch?${new URLSearchParams({ pod: load.loadId })}#pod-panel`} className="underline underline-offset-4" aria-label={aria}>
          {label}
        </Link>
      </div>
    ) : null;
  if (!known) {
    return <span className="text-muted">Delivered. Documents can&apos;t be shown right now.</span>;
  }
  if (!pod) {
    return (
      <div data-testid="pod-status">
        <span className="status-badge" data-status="pod-missing">
          POD missing
        </span>
        {add("Add POD", `Add proof of delivery for ${load.orderReference}`)}
      </div>
    );
  }
  return (
    <div data-testid="pod-status">
      <span className="status-badge" data-status="pod-received">
        POD received
      </span>
      <div className="text-muted mt-1" data-testid="pod-details">
        Version {pod.version}, {describeDocument(pod)}, uploaded {pod.uploaded}
      </div>
      <div className="mt-1">
        <a
          href={`/api/session/documents/download?${new URLSearchParams({ loadId: load.loadId, documentId: pod.documentId })}`}
          className="underline underline-offset-4"
          aria-label={`Download the POD for ${load.orderReference}`}
          download
        >
          Download
        </a>
      </div>
      {add("Add a new version", `Add a new POD version for ${load.orderReference}`)}
    </div>
  );
}

/** #95: an event time before or after the assignment window. Text, not only colour. */
function OutsideWindow() {
  return (
    <span className="warning-text" data-testid="outside-window">
      {" "}
      (outside the assignment window)
    </span>
  );
}
