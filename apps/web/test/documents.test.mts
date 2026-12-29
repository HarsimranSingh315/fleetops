// PB-02b.3 documents and evidence: the website's pure rules (the API decides every upload again).

import assert from "node:assert/strict";
import { describe, it } from "node:test";

import {
  checkFile,
  documentHistory,
  MAX_UPLOAD_BYTES,
  sizeText,
  type StoredDocument,
  uploadEndpoint,
  uploadErrorMessage,
  uploaderText,
  uploadTypes,
} from "../src/lib/documents.ts";

const doc = (documentType: string, version: number, over: Partial<StoredDocument> = {}): StoredDocument => ({
  documentId: `${documentType}-${version}`,
  loadId: "0b1e2a3c-4d5e-4f60-8a71-b2c3d4e5f607",
  documentType,
  version,
  fileName: `${documentType}.pdf`,
  contentType: "application/pdf",
  sizeBytes: 2048,
  sha256: "a".repeat(64),
  uploadedAt: `2026-12-1${version}T10:00:00Z`,
  uploaded: "Dec 10, 08:15 (UTC-06:00)",
  ...over,
});

describe("documents and evidence", () => {
  it("DOC01_aFileIsCheckedForSizeAndTypeBeforeItIsSent", () => {
    assert.equal(checkFile(null), "no-file");
    assert.equal(checkFile({ name: "receipt.pdf", size: 0, type: "application/pdf" }), "no-file");
    assert.equal(checkFile({ name: "receipt.pdf", size: MAX_UPLOAD_BYTES + 1, type: "application/pdf" }), "file-too-large");
    assert.equal(checkFile({ name: "receipt.pdf", size: MAX_UPLOAD_BYTES, type: "application/pdf" }), null, "exactly 20 MB is fine");
    assert.equal(checkFile({ name: "setup.exe", size: 10, type: "application/octet-stream" }), "file-type");
    assert.equal(checkFile({ name: "photo.JPG", size: 10, type: "" }), null, "a phone photo with no type is judged by its name");
    assert.equal(checkFile({ name: "scan", size: 10, type: "image/png" }), null);
  });

  it("DOC07_eachRoleIsOfferedOnlyTheUploadsItsPermissionsAllow", () => {
    const dispatch = ["loads.view", "loads.dispatch"];
    const accounting = ["loads.view", "documents.upload_receipts"];
    const manager = ["loads.view"];
    assert.deepEqual(uploadTypes(dispatch), ["pod", "bol", "rate_confirmation", "lumper_receipt", "scale_ticket", "other_receipt"]);
    assert.deepEqual(uploadTypes(accounting), ["rate_confirmation", "lumper_receipt", "scale_ticket", "other_receipt"]);
    assert.deepEqual(uploadTypes(manager), []);
    assert.equal(uploadEndpoint("lumper_receipt", dispatch), "documents");
    assert.equal(uploadEndpoint("lumper_receipt", accounting), "receipts", "accounting uploads receipts through /receipts");
    assert.equal(uploadEndpoint("pod", accounting), null, "accounting can't upload a POD");
    assert.equal(uploadEndpoint("passport", dispatch), null);
  });

  it("DOC04_versionsOfEachTypeAreListedNewestFirstAndEarlierOnesStay", () => {
    const history = documentHistory([doc("lumper_receipt", 1), doc("pod", 1), doc("lumper_receipt", 3), doc("lumper_receipt", 2)]);
    assert.deepEqual(history.map((h) => h.documentType), ["pod", "lumper_receipt"], "in the usual order of types");
    assert.deepEqual(history[1]!.versions.map((v) => v.version), [3, 2, 1]);
  });

  it("DOC07_hiddenFinancialDetailsShowNothingAndFailuresSayNothingChanged", () => {
    assert.equal(sizeText(doc("rate_confirmation", 1, { contentType: null, sizeBytes: 0, fileName: null })), "");
    assert.equal(sizeText(doc("pod", 1, { sizeBytes: 3 * 1024 * 1024 })), "PDF, 3.0 MB");
    assert.match(uploadErrorMessage("blocked-by-scan"), /Nothing was saved/);
    assert.match(uploadErrorMessage("network-error"), /never saved twice/);
    assert.match(uploadErrorMessage("something-new"), /Nothing was changed/);
  });

  it("DOC04_eachVersionNamesWhoUploadedItAndMarksPeopleWhoLeft", () => {
    const id = "00000000-0000-4000-8000-000000000001";
    assert.equal(uploaderText({ membershipId: id, displayName: "Synthetic Dispatcher", active: true }), "Synthetic Dispatcher");
    assert.equal(
      uploaderText({ membershipId: id, displayName: "Synthetic Dispatcher", active: false }),
      "Synthetic Dispatcher (no longer with the company)",
    );
    assert.equal(uploaderText({ membershipId: id, displayName: null, active: false }), "a former team member");
    assert.equal(uploaderText({ membershipId: id, displayName: null, active: true }), "someone in your company");
    assert.equal(uploaderText({ membershipId: id, displayName: "  ", active: true }), "someone in your company");
    // An older API without the field: nothing is shown rather than a guess.
    assert.equal(uploaderText(undefined), null);
    assert.equal(uploaderText(null), null);
  });
});
