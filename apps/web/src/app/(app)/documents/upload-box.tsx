"use client";

import { useRouter } from "next/navigation";
import { useRef, useState } from "react";

import { checkFile, fileSizeText, UPLOAD_ACCEPT, uploadErrorMessage } from "@/lib/documents";

type Status = { kind: "idle" } | { kind: "uploading"; percent: number } | { kind: "done" } | { kind: "failed"; code: string };

/**
 * PB-02b.3: add a document or receipt to the load: drop a file in the box or choose one (on a phone the chooser offers
 * the camera and photos). The file is checked first (type, 20 MB), then sent with a progress bar. A refusal or a
 * broken connection saves nothing and changes none of the load's documents or evidence; "Retry" sends the same file
 * with the same key, so it is never stored twice. Without JavaScript the form still posts and the page explains the
 * outcome.
 */
export function UploadBox({
  loadId,
  origin,
  types,
  initialType,
  initialKey,
}: {
  loadId: string;
  origin: "charges" | "problems";
  types: { value: string; label: string }[];
  initialType: string;
  initialKey: string;
}) {
  const [file, setFile] = useState<File | null>(null);
  const [type, setType] = useState(types.some((t) => t.value === initialType) ? initialType : "");
  const [key, setKey] = useState(initialKey);
  const [status, setStatus] = useState<Status>({ kind: "idle" });
  const [over, setOver] = useState(false);
  const input = useRef<HTMLInputElement>(null);
  const router = useRouter();

  const choose = (chosen: File | null) => {
    setFile(chosen);
    // A different file is a different upload: a new key. The same file retried keeps its key.
    setKey(globalThis.crypto.randomUUID());
    const problem = checkFile(chosen ? { name: chosen.name, size: chosen.size, type: chosen.type } : null);
    setStatus(problem && chosen ? { kind: "failed", code: problem } : { kind: "idle" });
  };

  const send = () => {
    const problem = checkFile(file ? { name: file.name, size: file.size, type: file.type } : null);
    if (problem) return setStatus({ kind: "failed", code: problem });
    if (!type) return setStatus({ kind: "failed", code: "invalid-document-type" });
    const body = new FormData();
    body.set("loadId", loadId);
    body.set("origin", origin);
    body.set("documentType", type);
    body.set("idempotencyKey", key);
    body.set("file", file!, file!.name);
    const request = new XMLHttpRequest();
    request.open("POST", "/api/session/documents/evidence");
    request.setRequestHeader("Accept", "application/json");
    request.timeout = 120_000;
    request.upload.onprogress = (e) => {
      if (e.lengthComputable) setStatus({ kind: "uploading", percent: Math.min(99, Math.round((e.loaded / e.total) * 100)) });
    };
    request.onload = () => {
      let answer: { ok?: boolean; code?: string; documentId?: string | null } = {};
      try {
        answer = JSON.parse(request.responseText) as typeof answer;
      } catch {
        answer = { ok: false, code: "unavailable" };
      }
      if (answer.ok) {
        setStatus({ kind: "done" });
        // Read the page again from the server so the list, versions and evidence choices are up to date.
        router.push(`/${origin}/${loadId}?uploaded=${answer.documentId ?? "yes"}#documents`);
      } else if (answer.code === "signed-out") {
        // Sign-in is a server route, not a page: a full navigation (the router can't render it).
        // eslint-disable-next-line @next/next/no-location-assign-relative-destination
        globalThis.location.assign(`/auth/login?returnTo=${encodeURIComponent(`/${origin}/${loadId}`)}`);
      } else {
        setStatus({ kind: "failed", code: answer.code ?? "unavailable" });
      }
    };
    request.onerror = () => setStatus({ kind: "failed", code: "network-error" });
    request.ontimeout = () => setStatus({ kind: "failed", code: "network-error" });
    setStatus({ kind: "uploading", percent: 0 });
    request.send(body);
  };

  const busy = status.kind === "uploading" || status.kind === "done";
  return (
    <form
      method="post"
      action="/api/session/documents/evidence"
      encType="multipart/form-data"
      className="upload-box"
      data-testid="upload-box"
      onSubmit={(e) => {
        e.preventDefault();
        send();
      }}
    >
      <input type="hidden" name="loadId" value={loadId} />
      <input type="hidden" name="origin" value={origin} />
      <input type="hidden" name="idempotencyKey" value={key} />
      {/* Locked while a file is sending: the kind, the file and the drop area can't change mid-upload. */}
      <fieldset disabled={busy} className="contents" data-testid="upload-controls">
        <label className="field-label" htmlFor="upload-type">
          Kind of document
        </label>
        <select id="upload-type" name="documentType" required className="field" value={type} onChange={(e) => setType(e.target.value)}>
          <option value="">Choose…</option>
          {types.map((t) => (
            <option key={t.value} value={t.value}>
              {t.label}
            </option>
          ))}
        </select>
        <div
          className="drop-zone"
          data-over={over}
          data-testid="upload-drop"
          onDragOver={(e) => {
            e.preventDefault();
            if (!busy) setOver(true);
          }}
          onDragLeave={() => setOver(false)}
          onDrop={(e) => {
            e.preventDefault();
            setOver(false);
            if (busy) return;
            const dropped = e.dataTransfer.files[0] ?? null;
            if (dropped && input.current) {
              // Keep the form's own file field in step, so a plain post sends the same file.
              const transfer = new DataTransfer();
              transfer.items.add(dropped);
              input.current.files = transfer.files;
            }
            choose(dropped);
          }}
        >
          <p className="text-sm">Drop a PDF, JPEG or PNG here (up to 20 MB), or</p>
          <label className="button-secondary" htmlFor="upload-file" aria-disabled={busy}>
            Choose a file
          </label>
          <input
            ref={input}
            id="upload-file"
            name="file"
            type="file"
            accept={UPLOAD_ACCEPT}
            className="sr-only"
            onChange={(e) => choose(e.target.files?.[0] ?? null)}
          />
          {file ? (
            <p className="text-sm" data-testid="upload-file-name">
              {file.name}, {fileSizeText(file.size)}
            </p>
          ) : null}
        </div>
      </fieldset>
      {status.kind === "uploading" ? (
        <div role="status" aria-live="polite" className="text-sm">
          <progress max={100} value={status.percent} aria-label="Upload progress" data-testid="upload-progress" /> Uploading…{" "}
          {status.percent}%
        </div>
      ) : null}
      {status.kind === "done" ? (
        <p role="status" className="text-sm" data-testid="upload-done">
          Uploaded and checked. Updating the page…
        </p>
      ) : null}
      {status.kind === "failed" ? (
        <p role="alert" className="work-banner" data-tone="bad" data-testid="upload-error">
          {uploadErrorMessage(status.code)}
        </p>
      ) : null}
      <div className="actions">
        <button type="submit" className="button-primary" disabled={busy}>
          {status.kind === "failed" && file && ["network-error", "unavailable", "scanner-unavailable"].includes(status.code)
            ? "Retry upload"
            : "Upload"}
        </button>
      </div>
    </form>
  );
}
