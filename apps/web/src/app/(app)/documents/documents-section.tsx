import { randomUUID } from "node:crypto";

import { documentHistory, documentTypeName, sizeText, type StoredDocument, uploadEndpoint, uploaderText, uploadErrorMessage, uploadTypes } from "@/lib/documents";

import { UploadBox } from "./upload-box";

const when = (iso: string) => `${new Date(iso).toISOString().slice(0, 16).replace("T", " ")} UTC`;

/**
 * PB-02b.3: a load's documents on its charges and problems pages: each type with its versions newest first (DOC-04:
 * a replacement is the next version; earlier versions stay), the details as the preview (type, file name, size,
 * upload time in the organization's zone, fingerprint; the content itself is never rendered inside FleetOps until DOC-03, ADR-0021), a
 * download, and an upload box for the types this person may add. Financial documents show their file name and
 * fingerprint only to people with documents.financial.read (the API hides them).
 */
export function DocumentsSection({
  loadId,
  origin,
  documents,
  permissions,
  active,
  replaceType,
  uploadedId,
  uploadError,
}: {
  loadId: string;
  origin: "charges" | "problems";
  documents: StoredDocument[] | null;
  permissions: string[];
  active: boolean;
  replaceType: string | null;
  uploadedId: string | null;
  uploadError: string | null;
}) {
  const types = active ? uploadTypes(permissions) : [];
  const uploadKey = randomUUID();
  const groups = documents ? documentHistory(documents) : [];
  return (
    <section id="documents" aria-labelledby="documents-title" className="sheet charges-page mb-4" data-testid="documents-section">
      <h2 id="documents-title" className="text-base font-semibold">
        Documents{" "}
        {documents ? (
          <span className="text-muted font-normal" data-testid="documents-count">
            ({groups.length === 0 ? "none" : `${documents.length} file${documents.length === 1 ? "" : "s"}`})
          </span>
        ) : null}
      </h2>
      {uploadedId ? (
        <p role="status" className="work-banner" data-tone="good" data-testid="documents-uploaded">
          Document uploaded and checked. It is offered as evidence on this page.
        </p>
      ) : null}
      {uploadError ? (
        <p role="alert" className="work-banner" data-tone="bad" data-testid="documents-upload-error">
          {uploadErrorMessage(uploadError)}
        </p>
      ) : null}
      {documents === null ? (
        <p role="alert" className="text-sm" data-testid="documents-error">
          The documents couldn&apos;t be loaded. Nothing was changed. <a href={`/${origin}/${loadId}#documents`}>Try again</a>
        </p>
      ) : groups.length === 0 ? (
        <p className="text-sm text-muted" data-testid="documents-empty">
          No documents are on this load yet.
        </p>
      ) : (
        <ul className="charges">
          {groups.map((group) => {
            const latest = group.versions[0]!;
            const replace = active && uploadEndpoint(group.documentType, permissions) !== null;
            return (
              <li key={group.documentType} className="charge" data-testid="document-group" data-type={group.documentType}>
                <div className="charge-head">
                  <b>{documentTypeName(group.documentType)}</b>
                  <span className="tag" data-tone="neutral">
                    Version {latest.version}
                  </span>
                  {latest.documentId === uploadedId ? (
                    <span className="tag" data-tone="good">
                      Just uploaded
                    </span>
                  ) : null}
                </div>
                <DocumentDetails document={latest} />
                {replace ? (
                  <p className="text-sm">
                    <a href={`/${origin}/${loadId}?replace=${group.documentType}#documents`} data-testid="document-replace">
                      Replace with a new version
                    </a>{" "}
                    <span className="text-muted">(earlier versions stay)</span>
                  </p>
                ) : null}
                {group.versions.length > 1 ? (
                  <details className="charge-history">
                    <summary>Earlier versions ({group.versions.length - 1})</summary>
                    <ol data-testid="document-versions">
                      {group.versions.slice(1).map((v) => (
                        <li key={v.documentId}>
                          <DocumentDetails document={v} compact />
                        </li>
                      ))}
                    </ol>
                  </details>
                ) : null}
              </li>
            );
          })}
        </ul>
      )}
      {types.length > 0 && documents !== null ? (
        <details className="charge-form mt-3" open={replaceType !== null || uploadError !== null} data-testid="documents-add">
          <summary>{replaceType ? `Replace the ${documentTypeName(replaceType).toLowerCase()}` : "Add a document or receipt"}</summary>
          <UploadBox
            // A fresh box after each server render (e.g. after an upload), with a fresh key for the next file.
            key={uploadKey}
            loadId={loadId}
            origin={origin}
            types={types.map((t) => ({ value: t, label: documentTypeName(t) }))}
            initialType={replaceType ?? ""}
            initialKey={uploadKey}
          />
        </details>
      ) : null}
    </section>
  );
}

function DocumentDetails({ document: d, compact = false }: { document: StoredDocument; compact?: boolean }) {
  const size = sizeText(d);
  const by = uploaderText(d.uploadedBy);
  return (
    <div className="text-sm" data-testid="document-details">
      {compact ? <b>Version {d.version}: </b> : null}
      {d.fileName ?? <span className="text-muted">File name hidden for your role</span>}
      {size ? `, ${size}` : ""}, uploaded {d.uploaded ?? when(d.uploadedAt)}
      {by ? (
        <>
          {" "}
          by <span data-testid="document-uploader">{by}</span>
        </>
      ) : null}
      {d.sha256 ? <span className="text-muted"> · fingerprint {d.sha256.slice(0, 12)}</span> : null} ·{" "}
      <a href={`/api/session/documents/download?loadId=${d.loadId}&documentId=${d.documentId}`} download>
        Download{compact ? "" : " the latest"}
      </a>
    </div>
  );
}
