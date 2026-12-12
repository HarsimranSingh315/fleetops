# ADR-0021: Safe document processing in an isolated worker

- **Status:** **Proposed**, for founder approval. Written 12 Dec 2026 (founder decision on #102: write the
  proposal; the dependency and the worker are reviewed and approved separately).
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

## Decision (proposed)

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
- **A processed file is a new derivative record:**
  - `document_derivative` table: original document, kind (`processed`), processor name and version, SHA-256,
    size, page count, job, time;
  - stored under its own ID-only key next to the original.
- **Packets and previews use only processed files.** A document whose processing failed is marked **"needs
  attention"**: it can still be downloaded, but it can't go into a factoring packet.

### 4. Limits and failure codes

| Limit | Value | Failure code shown to the user |
| --- | --- | --- |
| File size | 20 MB (ADR-0020) | `file-too-large` (at upload) |
| PDF pages | 30 | `too-many-pages` |
| Image size after decoding | 50 megapixels | `image-too-large` |
| Encrypted PDF | refused | `pdf-encrypted` |
| Unreadable or malformed file | refused | `file-unreadable` |
| Time per job | 60 s | `processing-timeout` |
| Memory per job | 512 MB | `processing-out-of-memory` |

- **Retries:** failures caused by the file itself (all except timeout and out-of-memory) are **not retried**.
  Timeouts, out-of-memory and a lost worker are retried up to 3 times, then marked failed.
- **Audit (IDs only):** every outcome is audited as `document.processed` or `document.processing_failed`.

### 5. Licensing

- **Apache PDFBox** (with FontBox) is Apache-2.0, the same licence family as the rest of the stack.
- **Optional image codecs are left out:** PDFBox needs extra plugins for JBIG2 and JPEG 2000 images inside
  PDFs, and some of those plugins have unclear or non-OSI licences. A PDF with such images fails with
  `file-unreadable`, and the user is asked to scan again as a normal PDF or photo. This can be revisited
  with a licence check.
- **libheif** is LGPL-3.0. It is used as a separate command-line program, not linked into FleetOps code. It
  is installed in the worker image only.

### 6. Performance and cost

- **Target:** a 10-page scanned PDF processed in under 10 seconds (p95) on 1 vCPU. A photo in under 2
  seconds. To be measured, not assumed.
- **Cost:** no paid service. Locally, one more process. At hosting, the worker needs about 1 vCPU and 1–1.5 GB
  of memory: 2 jobs × 512 MB plus overhead. The hosting comparison is updated when hosting is chosen.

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
