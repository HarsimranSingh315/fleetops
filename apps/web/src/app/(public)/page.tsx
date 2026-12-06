import { getSystemStatus, type Health } from "@/lib/api";

// Always check live; never serve a cached status.
export const dynamic = "force-dynamic";

const LABEL: Record<Health, string> = { up: "Up", down: "Down", unknown: "Unknown" };
const TONE: Record<Health, string> = {
  up: "border-good text-good",
  down: "border-bad text-bad",
  unknown: "border-rule text-muted",
};

function StatusRow({ name, health, testId }: { name: string; health: Health; testId: string }) {
  return (
    <div className="flex items-center justify-between border-b border-rule px-5 py-4 last:border-b-0">
      <dt className="font-medium">{name}</dt>
      <dd>
        {/* Status is always written in words, never shown by colour alone (UX-03). */}
        <span
          data-testid={testId}
          className={`inline-block rounded border px-2.5 py-0.5 text-sm font-semibold ${TONE[health]}`}
        >
          {LABEL[health]}
        </span>
      </dd>
    </div>
  );
}

export default async function SystemStatusPage() {
  const status = await getSystemStatus();
  const allUp = status.api === "up" && status.database === "up";

  return (
    <>
      <h1 className="text-2xl font-semibold tracking-tight">System status</h1>
      <p className="mt-2 max-w-prose text-muted" role="status">
        {allUp
          ? "The API and database are running."
          : status.api === "down"
            ? "The web app can't reach the API. Start it with make api, then reload this page."
            : "The API is running but the database isn't healthy. Check that PostgreSQL is started (make up)."}
      </p>
      <dl className="mt-8 max-w-md rounded-md border border-rule bg-surface">
        <StatusRow name="API" health={status.api} testId="status-api" />
        <StatusRow name="Database" health={status.database} testId="status-database" />
      </dl>
      <p className="mt-4 text-xs text-muted">
        Checked at <time dateTime={status.checkedAt}>{status.checkedAt}</time> (UTC).
      </p>
    </>
  );
}
