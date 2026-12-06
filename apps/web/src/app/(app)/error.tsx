"use client";

/** Shown when a signed-in page fails unexpectedly (UX-05). No internals: the digest is for the operator's logs. */
export default function PageError({ reset }: { error: Error & { digest?: string }; reset: () => void }) {
  return (
    <div role="alert" className="max-w-prose">
      <h1 className="page-title">This page didn&apos;t load</h1>
      <p className="mt-2">Something went wrong on our side. Try again; if it keeps happening, tell your FleetOps administrator.</p>
      <button type="button" onClick={reset} className="button-secondary mt-4">
        Try again
      </button>
    </div>
  );
}
