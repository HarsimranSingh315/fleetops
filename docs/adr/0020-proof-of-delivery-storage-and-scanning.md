# ADR-0020: Proof of delivery storage and virus scanning for WF-03

- **Status:** Accepted, 9 Dec 2026 (founder decisions on #91: a ClamAV container; local disk storage that can
  move to cloud storage later). Refines [ADR-012](README.md) for the local and test environments.
- **Deciders:** Founder (approver); Claude (author)
- **Requirements:** DOC-01, DOC-02, DOC-04, DOC-05 (POD only), CR-14, SEC-06, SEC-08. Issue WF-03 slice B (#91).

## Context

Workflow 3 ends with proof of delivery (POD): a signed delivery receipt, as a PDF or a photo, attached to a
delivered load. Files from outside are the riskiest input FleetOps takes. The SRS says no document is stored
until its type is checked from its content (DOC-01) and it has passed a virus scan in quarantine (DOC-02);
every version is kept (DOC-04). The app has no hosting yet, so storage must work on the founder's Mac and in
CI, and move to cloud storage later without changing the business code.

## Decision

### 1. One upload, in this order

1. **Receive** the file into a quarantine folder, at most 20 MB, and take its SHA-256 checksum.
2. **Scan** it with ClamAV, whatever its type. A finding deletes the file, records `document.blocked`
   (IDs only) and answers 422 `blocked-by-scan`. If the scanner can't be reached, the file is deleted and the
   answer is 503 `scanner-unavailable`: **no scan, no file**.
3. **Check the type** from the first bytes: PDF, JPEG or PNG only, else 400 `file-type`. Scanning comes first
   so that the EICAR test file is blocked and logged, as the DOC-02 acceptance test asks.
4. **Store**, inside the idempotent command (CR-14): the person still has `loads.dispatch`, the load is this
   organization's and is delivered, the next version number (the load row is locked, so two uploads at once
   get versions 1 and 2), the `document` row (audited `document.uploaded`), then the file moves from
   quarantine to the store.

A new upload never replaces the old file: it is the next version. The API can't change or delete a document.

### 2. Scanner

- **ClamAV daemon (clamd)** in its own container: `clamav/clamav-debian:1.5` (runs natively on Apple silicon),
  started by `make up` and as a CI service. Port 3310 on 127.0.0.1 only.
- The API speaks clamd's `zINSTREAM` command over TCP: a few lines of Java, **no new library**.
- Backend tests use a stand-in scanner (`FakeClamd`) that speaks the same protocol. The browser test in CI
  uses the real ClamAV with the EICAR test file, put together at run time so the repository doesn't contain it.
- This scans inside the request. ADR-012's separate scan worker (a queue, retries, signature-age alarms)
  comes with hosting, before real documents (v0.4 gates).

### 3. Storage

- `DocumentStore` interface; `LocalDiskDocumentStore` now. Files live under
  `.data/documents/store/<organization>/<load>/<document>` (IDs only; never a name someone typed), with the
  quarantine folder beside it. `.data/` is ignored by Git.
- The folder is on the Mac, not in a Docker volume, because the API runs directly on the Mac (`make api`).
  Setting: `FLEETOPS_DOCUMENTS_DIR`.
- At hosting time an S3 or Azure Blob implementation replaces it behind the same interface (a later ADR, with
  cost).

### 4. Download

Always as an attachment, with the checked type, `nosniff`, a sandboxing Content Security Policy and
`no-store`, through the website's server (the browser never calls the API). Another organization's document
is 404.

### 5. Who

The roles that dispatch (`loads.dispatch`: owner, admin, dispatcher) add a POD; everyone with `loads.view`
sees and downloads it. A separate document permission can come later.

## Not in this slice

- HEIC photos and the 30-page PDF limit: they need DOC-03's sandboxed processing (rendering, re-encoding,
  removing active content).
- Other document types (rate confirmation, BOL, lumper receipt …), per-customer required documents.
- Driver camera capture and the offline queue (DOC-06).
- Real documents: synthetic files only until the v0.4 gates and the design partner's written authorization.

## Consequences

- Good: nothing reaches the store unscanned; a scanner outage stops uploads instead of letting files through.
- Good: one more local container, no new Java dependency, no paid service.
- Cost: ClamAV uses about 1–1.5 GB of memory and needs a minute or two to start.
- Risk: if the database commit fails after the file moved, the file stays without a row. It can't be reached
  (no row points to it); a clean-up job comes with the cloud store.
