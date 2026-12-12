# Document processing: dependency and licence review (DOC-03)

- **Issue:** #123 (part of #102 and #94). **Decision record:** ADR-0021 (accepted in direction, not implemented).
- **Status:** research only, 12 Dec 2026. **No dependency is added by this document.** Nothing here is legal advice;
  items marked *open* need the founder (and, for patents, a lawyer) before HEIC is turned on.
- Sources were read on 12 Dec 2026 and are listed at the end. Versions marked *observed* must be re-checked on
  the day the implementation PR is opened, and pinned there.

## 1. Summary

| Component | Use in FleetOps | Licence | Version observed | Verdict |
| --- | --- | --- | --- | --- |
| Apache PDFBox (`pdfbox`, `fontbox`, `pdfbox-io`) | Render PDF pages to images in the worker (ADR-0021 §1) | Apache-2.0 | 3.0.7 (latest 3.0.x feature release on the download page) | **Cleared in principle.** Same licence family as Spring Boot |
| Apache Commons Logging | Transitive dependency of PDFBox | Apache-2.0 | to pin from `mvn dependency:tree` | Cleared in principle |
| Bouncy Castle (`bcprov`, `bcpkix`) | Only needed by PDFBox for encrypted or signed PDFs | Bouncy Castle licence (MIT-style) | to pin | **Leave out at first.** Encrypted PDFs are refused (`file-unreadable`) as ADR-0021 says; signature evidence is kept by storing the original |
| JBIG2 / JPEG 2000 ImageIO plugins | Images inside some scanned PDFs | JBIG2 plugin Apache-2.0; JPEG 2000 (JAI) has its own licence | — | **Left out** (ADR-0021 §6). Such PDFs fail with a clear message |
| libheif | Convert iPhone HEIC photos to JPEG in the worker | LGPL-3.0 (library); sample programs MIT | 1.23.x seen in distribution packages in 2026; upstream release to pin | **Usable as a separate program, licence-wise.** Patent question open (section 4) |
| libde265 | HEVC decoder libheif uses for HEIC | LGPL-3.0 (library); sample programs GPL-3.0 | to pin from the distribution package | Same as libheif; **this is where the HEVC patent question sits** |
| x265 (HEVC encoder) | **Not needed:** FleetOps only decodes | GPL-2.0 | — | Do not install |

## 2. How each would be used (keeps FleetOps' own licence unaffected)

- **PDFBox:** an ordinary Maven dependency of the worker module only (not of `services/api`, so the main app's
  dependency set does not grow). Apache-2.0 asks that the licence and NOTICE files ship with any distribution;
  FleetOps is a hosted service, but we keep them in the worker image anyway.
- **libheif and libde265:** installed from the distribution's packages in the **worker container image only**,
  and called as a **separate command-line program** (`heif-dec`, or `heif-convert` in older packages) with a
  timeout, memory limit and no network, as ADR-0021 §5 describes. FleetOps code does not link against them, so
  LGPL linking rules don't reach FleetOps' code. If the worker image is ever *given* to someone (for example an
  on-premises install), LGPL-3.0 then requires: the licence text, the library's source (or a written offer), and
  the ability to swap in a modified library; installing from distribution packages satisfies this simply.
- Only the decoder packages are installed; no encoder (x265, kvazaar), no FFmpeg plugin.

## 3. Checks for the implementation PR (#102)

1. `mvn dependency:tree` output for the worker module, attached to the PR, with every transitive dependency's
   licence listed.
2. OSV-Scanner (already in CI, SEC-09) passes for the new packages, including the OS packages in the worker image.
3. The worker image's package list (`dpkg -l` or equivalent) attached, with exact libheif and libde265 versions.
4. `LICENSE`/`NOTICE` files for PDFBox, libheif and libde265 copied into the image under `/licenses`.
5. A test proves HEIC is refused with the "take the photo as JPEG" message while the HEIC switch is off.

## 4. Open questions (need the founder)

1. **HEVC patents (the main risk).** HEIC photos use HEVC (H.265) compression, which is covered by patents
   licensed through patent pools. Decoding HEIC on a commercial server may need a patent licence even though the
   software (libde265) is free. Open-source licences do not grant these patents. **Needs legal advice before HEIC
   is turned on in a paid product.** Until then, HEIC stays off (ADR-0021 says so already).
2. **Simpler alternative to compare:** ask drivers to send JPEG. iPhones can be set to capture JPEG ("Most
   Compatible"), and photos shared to many apps are converted to JPEG on the phone. A future driver app (DOC-06)
   can convert on the device. This avoids the server-side patent question entirely.
3. **Which base image** the worker uses (affects exact package versions and update speed). Decided with the
   implementation PR.
4. **Encrypted PDFs:** refuse (recommended, no Bouncy Castle) or support (adds Bouncy Castle and password
   handling)?

## 5. Recommendation

- Go ahead with PDFBox for PDF rendering when the implementation starts (Apache-2.0, no extra codecs, no
  Bouncy Castle).
- Build the HEIC path behind a switch that is **off**, so it can be tested on synthetic photos, and turn it on
  only after question 1 is answered in writing. If the answer is unclear, keep HEIC refused and use alternative 2.

## Sources

- PDFBox downloads (latest 3.0.x release): https://pdfbox.apache.org/download
- PDFBox 3.0 dependencies: https://pdfbox.apache.org/3.0/dependencies.html
- PDFBox licence (release notes): https://svn.apache.org/repos/asf/pdfbox/tags/3.0.1/RELEASE-NOTES.txt
- libheif licence and codecs: https://sources.debian.org/src/libheif/1.21.2-2/README.md and
  https://www.laxis.com/licenses/libheif-LGPL-3.0.txt
- libheif package licence (LGPL-3.0-only AND MIT) and 2026 versions: https://packagehub.suse.com/packages/libheif
- libde265 licence (library LGPL-3+, samples GPL-3+): https://metadata.ftp-master.debian.org/changelogs/main/libd/libde265/stable_copyright
- HEVC patent discussion (background only): https://discourse.gnome.org/t/is-gimp-violating-heif-heic-patents/18872
