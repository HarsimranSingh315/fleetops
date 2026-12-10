import { randomUUID } from "node:crypto";

import Link from "next/link";

import { describeDocument, DOCUMENT_ACCEPT, documentErrorMessage, type DocumentView, type LoadView } from "@/lib/dispatch";

/**
 * WF-03 slice B (#91): add proof of delivery to a delivered load. One file (PDF, JPEG or PNG, up to 20 MB);
 * FleetOps checks it and scans it for viruses before saving it. A new file never replaces the old one: it
 * becomes the next version. Works without JavaScript.
 */
export function PodPanel({ load, pod, error }: { load: LoadView; pod?: DocumentView; error?: string }) {
  return (
    <aside id="pod-panel" aria-labelledby="pod-heading" className="side-panel" data-testid="pod-panel">
      <div className="flex items-start justify-between gap-3">
        <h2 id="pod-heading" className="text-lg font-semibold">
          {pod ? "Add a new POD version" : "Add proof of delivery"}: {load.orderReference}
        </h2>
        <Link href="/dispatch" className="button-secondary">
          Close
        </Link>
      </div>
      {pod ? (
        <p className="mt-2 text-sm text-muted">
          Version {pod.version} ({describeDocument(pod)}) stays saved. The new file becomes version {pod.version + 1}.
        </p>
      ) : null}
      {error ? (
        <p role="alert" data-testid="pod-error" className="alert mt-4">
          {documentErrorMessage(error)}
        </p>
      ) : null}
      <form method="post" action="/api/session/documents/upload" encType="multipart/form-data" className="mt-4 space-y-3">
        <input type="hidden" name="idempotencyKey" value={randomUUID()} />
        <input type="hidden" name="loadId" value={load.loadId} />
        <label htmlFor="pod-file" className="block text-sm font-medium">
          Signed POD or delivery receipt
        </label>
        <p id="pod-file-help" className="text-sm text-muted">
          A PDF, JPEG or PNG, up to 20 MB. It is checked for viruses before it is saved.
        </p>
        <input id="pod-file" name="file" type="file" required accept={DOCUMENT_ACCEPT} aria-describedby="pod-file-help" />
        <button type="submit" className="button-primary">
          Upload POD
        </button>
      </form>
    </aside>
  );
}
