# ADR-0021: Safe document processing in an isolated worker

- **Status:** **Accepted in direction**, founder, 12 Dec 2026, after review: Apache PDFBox, an isolated
  worker, HEIC via libheif, rendered processed copies, metadata removed by default, originals unchanged,
  30 pages, 20 MB. **Not implemented.**
- **Founder decisions, 12 Dec 2026 (#123):** HEIC stays **disabled** until the HEVC licensing question is
  resolved ([licence review](../engineering/document-processing-licence-review.md)); PDF, JPEG and PNG
  processing may proceed after the dependency checks; encrypted and password-protected PDFs are refused with a
  clear message; originals, processed copies, checksums, processor versions and provenance are kept. The HEIC
  question does not block the rest. Before the implementation PR:
  - verify libheif's licence and how it is packaged (section 6);
  - close the remaining risks in section 9.

  The implementation is its own PR (#102).
- **Deciders:** Founder (approver); Claude (author)
- **Requirements:** DOC-03, DOC-01, DOC-04, FIN-08 (needs processed files), SEC-08. Builds on
  [ADR-0020](0020-proof-of-delivery-storage-and-scanning.md); refines [ADR-012](README.md) (separate worker).

## Context

Today an uploaded POD is virus-scanned, its type is read from its content, and it is stored unchanged
(ADR-0020). That is enough to keep and download it, but not enough to **open, render, combine or send** it.
DOC-03 asks for more:
- PDFs are rendered or merged in a sandboxed worker with time and memory limits.
- Images are re-encoded, with metadata stripped.
- Active PDF content is removed.
- A malformed file fails safely without stopping other jobs.

Slice B also deferred two things: **HEIC** photos (iPhone default) and the **30-page limit** for PDFs. The
factoring packet (FIN-08) needs processed files.

## Decision

### 1. A separate worker process, jobs in PostgreSQL

- **New process `document-worker`**, in the same repository, separate from the API. Locally, `make worker`
  runs it; it gets its own container at hosting time. No new paid service and no message broker.
- **Jobs live in a `document_processing_job` table:** document, status (queued, running, succeeded, failed),
  attempts, failure code, times.
  - The upload adds a job in the same transaction that stores the document.
  - The worker claims jobs with `FOR UPDATE SKIP LOCKED`, so two workers never take the same job.
  - A lease time lets an abandoned job be picked up again.
- **Each job runs in its own short-lived child process** (one JVM per job):
  - memory cap (`-Xmx512m`, plus a container limit at hosting);
  - wall-clock timeout of 60 s;
  - no network access;
  - a temporary directory deleted afterwards.

  A crash or a hang kills only that child. The worker records the failure and carries on with the next job,
  which is the DOC-03 acceptance.
- **Concurrency:** 2 jobs at a time by default (a setting).

### 2. What each file type gets

| Input | Processing | Library |
| --- | --- | --- |
| PDF | Refuse if encrypted, over 30 pages, or unreadable. **Render each page to an image at 200 dpi and build a new PDF from those images.** This removes JavaScript, embedded files, actions, forms and links, because none of them survive rendering. | Apache PDFBox 3.x |
| JPEG, PNG | Decode, re-encode as JPEG (quality 85), longest side at most 3000 px, **all metadata removed**. | JDK ImageIO |
| HEIC | Convert to PNG with `heif-dec` from libheif inside the child process, then as JPEG/PNG. | libheif (command-line tool) |

- **Text is lost** in the rendered PDF. That's acceptable for scanned PODs and receipts, which is what
  carriers upload. The original stays available, see below.
- **Option for the founder:** instead of rendering, *clean* the PDF by deleting the JavaScript,
  embedded-file and action entries with PDFBox. This keeps text and size but is less certain to remove
  everything. The recommendation is rendering.
- **Metadata policy:** DOC-03 allows keeping capture time and GPS "when the policy allows". Default: **remove
  all metadata**. Keeping capture time or GPS is a later per-organization setting. GPS is personal data
  about the driver.

### 3. Originals and processed versions (provenance)

- **The original is never changed.** It stays scanned, stored and downloadable as an attachment.
- **A processed file is a new derivative record**, and more kinds can be added later without changing originals:
  - `document_derivative` table: original document, kind (`processed`), processor name and version, SHA-256,
    size, page count, job, time;
  - stored under its own ID-only key next to the original.
- **Derivative kinds:** `processed` now. Later, for search, rate-confirmation extraction and invoice
  checks: `searchable_text` (text taken from a born-digital original before rendering), `ocr_text` and
  `ocr_pdf`. Each needs its own approval (AI and OCR phases). Every derivative records:
  - the original's ID and SHA-256;
  - its own SHA-256 and size;
  - the processor name and version;
  - the settings used (dpi, quality, limits);
  - the job and the time.

  So any derivative can be traced back to the exact original it came from.
- **Digital signatures:** rendering removes a PDF's digital signature. The worker checks whether the
  original has signature fields (PDFBox signature dictionaries) and records `has_digital_signature`. Such a
  document is shown as "digitally signed original". The processed copy is labelled as an unsigned rendering,
  and the signature evidence stays in the untouched original. Signature *validity* isn't checked here; that
  needs its own decision (trust lists, revocation).
- **Packets and previews use only processed files.** A document whose processing failed is marked **"needs
  attention"**: it can still be downloaded, but it can't go into a factoring packet.

### 4. Processing states

Each document has an explicit processing state:
- `pending`: the job is queued;
- `processing`: a child process has claimed it;
- `processed`: a derivative is stored;
- `failed`, with a failure code: quarantined for downstream use. The original is still downloadable, but the
  document can't go into a packet or an invoice;
- `not_applicable`: a type that isn't processed.

States only move forward. A retry goes back to `pending`, but only from a retryable failure, and every change
is audited.

**Existing documents:** PODs uploaded before the worker exists get `pending` jobs from an additive migration.
Until each is processed, it behaves as today (downloadable, not packet-ready). Nothing is deleted or rewritten.

### 5. Limits and failure codes

| Limit | Value | Failure code shown to the user |
| --- | --- | --- |
| File size | 20 MB (ADR-0020) | `file-too-large` (at upload) |
| PDF pages | 30 | `too-many-pages` |
| Image size after decoding | 50 megapixels | `image-too-large` |
| Encrypted PDF | refused | `pdf-encrypted` |
| Unreadable or malformed file | refused | `file-unreadable` |
| Time per job | 60 s | `processing-timeout` |
| Memory per job | 512 MB | `processing-out-of-memory` |
| CPU per job | 1 core; the child is stopped at the time limit | `processing-timeout` |
| Output size | processed file at most 25 MB; at most 30 rendered pages | `output-too-large` |

- **Retries:** failures caused by the file itself (all except timeout and out-of-memory) are **not retried**.
  Timeouts, out-of-memory and a lost worker are retried up to 3 times, then marked failed.
- **Audit (IDs only):** every outcome is audited as `document.processed` or `document.processing_failed`.

### 6. Licensing

- **Apache PDFBox** (with FontBox) is Apache-2.0, the same licence family as the rest of the stack.
- **Optional image codecs are left out:** PDFBox needs extra plugins for JBIG2 and JPEG 2000 images inside
  PDFs, and some of those plugins have unclear or non-OSI licences. A PDF with such images fails with
  `file-unreadable`, and the user is asked to scan again as a normal PDF or photo. This can be revisited
  with a licence check.
- **libheif** is LGPL-3.0. It is used as a separate command-line program, not linked into FleetOps code. It
  is installed in the worker image only.
  - **To verify before implementation** (founder condition): the exact package and version; its codec
    dependencies (HEVC decoding usually comes from libde265, LGPL-3.0); patent notes for HEVC decoding in
    Canada and the US; and that running it as a separate program keeps FleetOps' own licence unaffected.
  - If any of these fails, HEIC stays refused with a clear message: "Take the photo as JPEG, or export it as
    JPEG".

### 7. Performance and cost

- **Target:** a 10-page scanned PDF processed in under 10 seconds (p95) on 1 vCPU. A photo in under 2
  seconds. To be measured, not assumed.
- **Cost:** no paid service. Locally, one more process. At hosting, the worker needs about 1 vCPU and 1–1.5 GB
  of memory: 2 jobs × 512 MB plus overhead. The hosting comparison is updated when hosting is chosen.

### 8. Tenant isolation

The worker uses the API's database role, never an owner or operator role. For each job it sets the job's
organization for its own transaction. It reads only that organization's document row and storage key. It
writes derivatives with composite tenant keys under forced row-level security. A job can't name another
organization's file: the storage key is checked to start with the job's organization ID.

### 9. Remaining technical risks (to close before or in the implementation PR)

| Risk | How it is handled or checked |
| --- | --- |
| PDFBox parser bugs on hostile files | Process per job with memory and time caps; fuzz tests; pin and update PDFBox for security fixes |
| Decompression bombs (tiny file, huge image) | Pixel limit checked from headers before full decoding; output cap |
| Child process escaping limits | Container cgroup limits at hosting; locally, JVM caps plus a watchdog that kills at the time limit |
| Disk filling with temp files | Per-job temp directory deleted in `finally`; a startup sweep removes leftovers |
| libheif licence or patent concerns | Section 6 checks; HEIC refused if not cleared |
| Rendered copies too large for factors | Measured on synthetic samples; dpi and quality are settings (A-11) |
| Lost signature evidence | Original kept unchanged; `has_digital_signature` recorded; copy labelled |
| Backlog of existing documents | Jobs queued gradually; the API is unaffected |

## Testing (when implemented)

- Malformed and truncated PDFs generated in the tests, plus random-byte fuzzing, prove that the job fails
  with a code, the worker keeps running, and the next job succeeds.
- A synthetic PDF with JavaScript, an embedded file and an open action (built with PDFBox in the test)
  comes out with none of them.
- A JPEG with EXIF GPS comes out with no metadata.
- A 31-page PDF is refused with `too-many-pages`.
- Timeout and out-of-memory are forced with a test hook.
- Two workers on one job queue never process the same job twice.
- Tenant isolation: the worker sets the job's organization for every database call; no cross-tenant reads.
- Every state transition, including the retry rules and the "quarantined from packets" behaviour.
- Existing documents get jobs and process in order.
- A signed synthetic PDF is detected and labelled; its original stays byte-for-byte identical.

## Not decided here

- The hosting container and its limits (with FND-21).
- The per-organization metadata policy.
- OCR or text extraction: that's the AI extraction phase, with its own approval.

## Consequences

- **Good:** DOC-03 is met with one Apache-2.0 library and the JDK. Malformed files can't take the API down.
  Originals are kept, and every processed file says where it came from.
- **Cost:** a second process to run and monitor, one database table and one derivative table, and the
  libheif tool in the worker image.
- **Risk:** rendering makes larger PDFs than the original, possibly several MB for 30 pages. It is checked
  against the factoring packet size limits when A-11 (factoring terms) is known.
