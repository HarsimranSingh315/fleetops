/** PB-02b.2: shown while a load's problems are read. */
export default function Loading() {
  return (
    <>
      <h1 className="page-title">Problems</h1>
      <p className="mt-4 text-muted" role="status" aria-live="polite" data-testid="problems-loading">
        Loading the load&apos;s problems…
      </p>
    </>
  );
}
