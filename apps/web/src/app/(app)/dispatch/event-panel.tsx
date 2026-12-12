import { randomUUID } from "node:crypto";

import Link from "next/link";

import { deliveryErrorMessage, type LoadView, nextEventLabel, STOP_NAMES } from "@/lib/dispatch";

const field = "mt-1 w-full rounded border border-rule bg-surface px-2 py-1";

/**
 * WF-03 (#91): record the next stop event of one load, as entered by the office (DSP-10, office side). The API
 * decides which event is next; the panel only asks when it happened, as a local time in the organization's
 * zone. Works without JavaScript.
 */
export function EventPanel({ load, error }: { load: LoadView; error?: string }) {
  const next = load.nextEvent!;
  const stop = load.stops.find((s) => s.stopId === next.stopId)!;
  const verb = next.eventType === "arrived" ? "arrival" : "departure";
  return (
    <aside id="event-panel" aria-labelledby="event-heading" className="side-panel" data-testid="event-panel">
      <div className="flex items-start justify-between gap-3">
        <h2 id="event-heading" className="text-lg font-semibold">
          {nextEventLabel(next)}: {load.orderReference}
        </h2>
        <Link href="/dispatch" className="button-secondary">
          Close
        </Link>
      </div>
      <p className="mt-2 text-sm text-muted">
        Stop {stop.sequence}, {STOP_NAMES[stop.type].toLowerCase()}: {stop.locationLabel}
      </p>
      {error ? (
        <p role="alert" data-testid="event-error" className="alert mt-4">
          {deliveryErrorMessage(error)}
        </p>
      ) : null}
      <form method="post" action="/api/session/loads/event" className="mt-4 space-y-3">
        <input type="hidden" name="idempotencyKey" value={randomUUID()} />
        <input type="hidden" name="loadId" value={load.loadId} />
        <input type="hidden" name="stopId" value={next.stopId} />
        <input type="hidden" name="type" value={next.eventType} />
        <label htmlFor="event-time" className="block text-sm font-medium">
          When did the {verb} happen?
        </label>
        <p id="event-time-help" className="text-sm text-muted">
          Filled in with the current time. Change it if the {verb} happened earlier. In your organization&apos;s time
          zone ({load.assignment?.timeZone ?? "organization time"}).
        </p>
        <input
          id="event-time"
          name="occurredAt"
          type="datetime-local"
          required
          defaultValue={next.suggestedLocal}
          aria-describedby="event-time-help"
          className={field}
        />
        <button type="submit" className="button-primary">
          Record {verb}
        </button>
      </form>
    </aside>
  );
}
