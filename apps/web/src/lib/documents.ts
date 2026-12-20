/**
 * PB-02b.3 documents and evidence: the pure parts. The API owns every rule: who may upload (loads.dispatch through
 * /documents, any type; documents.upload_receipts through /receipts, receipt types only), the real file type read
 * from the content (DOC-01), the virus scan (DOC-02), who uploaded each file (audit history), versions (DOC-04: a new upload of a type is the next version;
 * earlier versions stay), delivered loads only, and the audit history. This module chooses what to offer, checks a
 * file before sending it, and names things.
 *
 * Preview: a document's content is never opened or rendered inside FleetOps until safe processing exists (DOC-03,
 * ADR-0021); the details (type, file name, size, version, upload time, fingerprint) are the preview, and the file
 * is downloaded as an attachment.
 */

import { DOCUMENT_TYPES } from "./charges.ts";

export type StoredDocument = {
  documentId: string;
  loadId: string;
  documentType: string;
  version: number;
  /** Hidden (null, size 0) for a financial document without documents.financial.read (ADR-0028 step 1). */
  fileName: string | null;
  contentType: string | null;
  sizeBytes: number | null;
  sha256: string | null;
  uploadedAt: string;
  /** The upload time as text in the organization's zone, e.g. "Dec 10, 08:15 (UTC-06:00)". */
  uploaded: string | null;
  /** DOC-04: who uploaded this version (kept per version; absent from an older API). */
  uploadedBy?: DocumentUploader | null;
};

export type DocumentUploader = { membershipId: string; displayName: string | null; active: boolean };

/**
 * DOC-04: the uploader as shown beside a version: the name, "(no longer with the company)" once they have left, or a
 * plain fallback when the name can't be shown (the API gives no name for someone who has left: "a former team member"). Null when the API gave no uploader (nothing is shown then).
 */
export function uploaderText(uploader: DocumentUploader | null | undefined): string | null {
  if (!uploader) return null;
  const name = uploader.displayName?.trim();
  if (!name) return uploader.active ? "someone in your company" : "a former team member";
  return uploader.active ? name : `${name} (no longer with the company)`;
}

/** DocumentService.TYPES and RECEIPT_TYPES. */
export const ALL_TYPES = ["pod", "bol", "rate_confirmation", "lumper_receipt", "scale_ticket", "other_receipt"];
export const RECEIPT_TYPES = ["rate_confirmation", "lumper_receipt", "scale_ticket", "other_receipt"];

/** DOC-01: at most 20 MB; PDF, JPEG or PNG (a hint for the chooser; the API reads the real type from the content). */
export const MAX_UPLOAD_BYTES = 20 * 1024 * 1024;
export const UPLOAD_ACCEPT = ".pdf,.jpg,.jpeg,.png,application/pdf,image/jpeg,image/png";
const EXTENSIONS = /\.(pdf|jpe?g|png)$/i;
const MIME = ["application/pdf", "image/jpeg", "image/png"];

/**
 * Which API upload a person uses for a document type, or null when they may not upload it: dispatch permissions use
 * /documents (any type); otherwise documents.upload_receipts uses /receipts (receipt types only).
 */
export function uploadEndpoint(documentType: string, permissions: readonly string[]): "documents" | "receipts" | null {
  if (!ALL_TYPES.includes(documentType)) return null;
  if (permissions.includes("loads.dispatch")) return "documents";
  if (permissions.includes("documents.upload_receipts") && RECEIPT_TYPES.includes(documentType)) return "receipts";
  return null;
}

/** The document types a person may upload, in the order offered. */
export function uploadTypes(permissions: readonly string[]): string[] {
  return ALL_TYPES.filter((t) => uploadEndpoint(t, permissions) !== null);
}

/** Checks a chosen file before sending it (the API checks again from the content). Null when it may be sent. */
export function checkFile(file: { name: string; size: number; type: string } | null): string | null {
  if (!file || file.size === 0) return "no-file";
  if (file.size > MAX_UPLOAD_BYTES) return "file-too-large";
  if (!EXTENSIONS.test(file.name) && !MIME.includes(file.type)) return "file-type";
  return null;
}

/** A load's documents grouped by type, each with its versions newest first; types in the usual order. */
export function documentHistory(documents: readonly StoredDocument[]): { documentType: string; versions: StoredDocument[] }[] {
  const byType = new Map<string, StoredDocument[]>();
  for (const d of documents) byType.set(d.documentType, [...(byType.get(d.documentType) ?? []), d]);
  const order = (t: string) => (ALL_TYPES.includes(t) ? ALL_TYPES.indexOf(t) : ALL_TYPES.length);
  return [...byType.entries()]
    .sort(([a], [b]) => order(a) - order(b) || a.localeCompare(b))
    .map(([documentType, versions]) => ({ documentType, versions: [...versions].sort((a, b) => b.version - a.version) }));
}

export const documentTypeName = (type: string) => DOCUMENT_TYPES[type] ?? type.replaceAll("_", " ");

/** "PDF, 240 KB": the kind and the size in whole KB (at least 1) or MB with one decimal; "" when hidden. */
export function sizeText(d: Pick<StoredDocument, "contentType" | "sizeBytes">): string {
  if (!d.sizeBytes || d.contentType === null) return "";
  const kind = d.contentType === "application/pdf" ? "PDF" : d.contentType === "image/png" ? "PNG" : "JPEG";
  const size = d.sizeBytes >= 1024 * 1024 ? `${(d.sizeBytes / (1024 * 1024)).toFixed(1)} MB` : `${Math.max(1, Math.round(d.sizeBytes / 1024))} KB`;
  return `${kind}, ${size}`;
}

/** The size of a chosen file, for the upload box. */
export const fileSizeText = (bytes: number) =>
  bytes >= 1024 * 1024 ? `${(bytes / (1024 * 1024)).toFixed(1)} MB` : `${Math.max(1, Math.round(bytes / 1024))} KB`;

/** Plain messages for upload refusals: the website's own checks and the API's codes. */
export function uploadErrorMessage(code: string): string {
  const messages: Record<string, string> = {
    "no-file": "Choose a file first, or drop one in the box.",
    "file-too-large": "The file is over 20 MB. Scan it at a lower resolution, or as a PDF.",
    "file-type": "Upload a PDF, JPEG or PNG file.",
    "invalid-document-type": "Choose what kind of document this is.",
    "blocked-by-scan": "The virus scan blocked this file. Nothing was saved, and the load's documents are as they were. Ask the sender for a clean copy.",
    "scanner-unavailable": "Files can't be checked for viruses right now, so nothing was saved. Try again in a few minutes.",
    "not-delivered": "Documents are added once the load is delivered.",
    "not-allowed": "Your role can't upload this kind of document.",
    "not-found": "That load isn't on this organization's board.",
    "organization-suspended": "This organization is suspended. You can view, but not change anything.",
    "request-in-progress": "This file is still being saved. Refresh the page in a moment.",
    IDEMPOTENCY_KEY_REUSED: "That upload was already used for another file. Choose the file again.",
    "network-error": "The upload stopped before FleetOps confirmed it. Nothing is lost: retry, and the same file is never saved twice.",
    unavailable: "FleetOps couldn't save the file just now. Nothing was changed; try again.",
  };
  return messages[code] ?? "The file couldn't be saved. Nothing was changed; try again.";
}
