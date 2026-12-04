# Scanner canaries (SEC-09)

These files are **deliberately insecure**. CI scans them to prove that the security scanners still
work: if a scan of these files finds nothing, the scanner or its rules are broken and CI fails.

- `known-vulnerable.npm-lock.json`: an npm lock file pinning `minimist` 1.2.5 (critical
  CVE-2021-44906). The unusual file name keeps GitHub's dependency graph and Dependabot from treating
  it as a real dependency.
- `semgrep-canary/InsecureExample.java`: SQL built from user input, MD5 and DES.

They are never built, installed or shipped, and the normal scans skip this folder. Do not copy
anything from here into real code.
