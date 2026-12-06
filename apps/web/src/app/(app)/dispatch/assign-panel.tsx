import { randomUUID } from "node:crypto";

import Link from "next/link";

import {
  assignmentErrorMessage,
  type Availability,
  LOCAL_DATE_TIME,
  type LoadView,
  RESOURCE_STATUS_NAMES,
  type ResourceView,
  STOP_NAMES,
} from "@/lib/dispatch";
import { apiAction } from "@/lib/fleetops-api";

const field = "mt-1 w-full rounded border border-rule bg-surface px-2 py-1";

/**
 * WF-02 (#87): the side panel to assign a driver and a truck to one planned load. Works without JavaScript in
 * two steps: pick the window and check availability (GET, same page), then pick a driver and a truck and save
 * (POST, with an idempotency key). Busy and out-of-service resources are shown with their reason, in text and
 * colour, and can't be chosen; the API refuses them anyway.
 */
export async function AssignPanel({ load, start, end, error }: { load: LoadView; start?: string; end?: string; error?: string }) {
  const windowGiven = start !== undefined && end !== undefined && LOCAL_DATE_TIME.test(start) && LOCAL_DATE_TIME.test(end);
  let availability: Availability | null = null;
  let windowError: string | null = null;
  if (windowGiven) {
    const result = await apiAction<Availability>(
      `/api/v1/resources/availability?${new URLSearchParams({ start: start!, end: end! })}`,
      { method: "GET" },
    );
    if (result.ok && result.data) {
      availability = result.data;
    } else if (!result.ok) {
      windowError = result.code;
    }
  } else if (start !== undefined || end !== undefined) {
    windowError = "invalid-window";
  }
  const shownError = error ?? windowError;

  return (
    <aside id="assign-panel" aria-labelledby="assign-heading" className="side-panel" data-testid="assign-panel">
      <div className="flex items-start justify-between gap-3">
        <h2 id="assign-heading" className="text-lg font-semibold">
          Assign resources to {load.orderReference}
        </h2>
        <Link href="/dispatch" className="button-secondary">
          Close
        </Link>
      </div>
      <ol className="stop-list mt-2 text-sm text-muted">
        {load.stops.map((stop) => (
          <li key={stop.sequence}>
            {stop.sequence}. {STOP_NAMES[stop.type] ?? stop.type}: {stop.locationLabel}
          </li>
        ))}
      </ol>

      {shownError ? (
        <p role="alert" data-testid="assign-error" className="alert mt-4">
          {assignmentErrorMessage(shownError)}
        </p>
      ) : null}

      <form method="get" action="/dispatch" className="mt-4 space-y-3">
        <input type="hidden" name="assign" value={load.loadId} />
        <fieldset>
          <legend className="text-sm font-semibold">
            1. Planned window{availability ? ` (${availability.timeZone})` : ""}
          </legend>
          <label htmlFor="assign-start" className="mt-2 block text-sm font-medium">
            Start
          </label>
          <input id="assign-start" name="start" type="datetime-local" required defaultValue={start} className={field} />
          <label htmlFor="assign-end" className="mt-2 block text-sm font-medium">
            End
          </label>
          <input id="assign-end" name="end" type="datetime-local" required defaultValue={end} className={field} />
        </fieldset>
        <button type="submit" className="button-secondary">
          Check availability
        </button>
      </form>

      {availability ? (
        <form method="post" action="/api/session/assignments/create" className="mt-6 space-y-4">
          <input type="hidden" name="idempotencyKey" value={randomUUID()} />
          <input type="hidden" name="loadId" value={load.loadId} />
          <input type="hidden" name="start" value={start} />
          <input type="hidden" name="end" value={end} />
          <ResourcePicker legend="2. Driver" name="driverId" resources={availability.drivers} empty="No drivers yet." />
          <ResourcePicker legend="3. Truck" name="truckId" resources={availability.trucks} empty="No trucks yet." />
          <button type="submit" className="button-primary">
            Save assignment
          </button>
        </form>
      ) : null}
    </aside>
  );
}

function ResourcePicker({ legend, name, resources, empty }: { legend: string; name: string; resources: ResourceView[]; empty: string }) {
  return (
    <fieldset>
      <legend className="text-sm font-semibold">{legend}</legend>
      {resources.length === 0 ? (
        <p className="mt-1 text-sm text-muted">{empty}</p>
      ) : (
        <ul className="mt-1 space-y-1">
          {resources.map((r) => {
            const id = `${name}-${r.id}`;
            const free = r.status === "available";
            return (
              <li key={r.id} className="resource-option" data-testid={`resource-${r.name}`}>
                <input type="radio" id={id} name={name} value={r.id} required disabled={!free} aria-describedby={`${id}-status`} />
                <label htmlFor={id} className={free ? "font-medium" : "font-medium text-muted"}>
                  {r.name}
                </label>
                <span id={`${id}-status`} className="resource-status" data-status={r.status}>
                  {RESOURCE_STATUS_NAMES[r.status]}
                  {r.reason ? `: ${r.reason}` : ""}
                </span>
              </li>
            );
          })}
        </ul>
      )}
    </fieldset>
  );
}
