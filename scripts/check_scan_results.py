"""Decide whether CI passes after the security scans (SEC-09, issue #10).

Reads the JSON written by the scanners, prints every finding, and fails only on serious ones:

  osv      OSV-Scanner dependency results. Fails on HIGH or CRITICAL (CVSS 7.0 or more).
           Findings with no published severity are listed as warnings so a person can check them.
  semgrep  Semgrep static-analysis results. Fails on ERROR findings; WARNING/INFO are listed only.

--expect-findings turns the check around for the canary runs: CI scans a file that is known to be
bad, and the check fails if the scanner found nothing (a broken scanner must not look like "clean").

Usage:
  python3 scripts/check_scan_results.py osv osv.json
  python3 scripts/check_scan_results.py semgrep semgrep.json
  python3 scripts/check_scan_results.py osv canary.json --expect-findings
"""

from __future__ import annotations

import argparse
import json
import sys
from dataclasses import dataclass
from pathlib import Path

FAIL_SCORE = 7.0
LABEL_SCORES = {"LOW": 2.0, "MODERATE": 5.0, "MEDIUM": 5.0, "HIGH": 7.5, "CRITICAL": 9.5}


@dataclass
class Finding:
    where: str
    ids: str
    level: str  # "fail", "warn" or "info"
    detail: str


def _score(value) -> float | None:
    """A numeric CVSS score or a severity word, as a number; None when unknown."""
    if value is None or value == "":
        return None
    try:
        return float(value)
    except (TypeError, ValueError):
        return LABEL_SCORES.get(str(value).strip().upper())


def osv_findings(data: dict) -> list[Finding]:
    findings = []
    for result in data.get("results") or []:
        source = (result.get("source") or {}).get("path", "?")
        for pkg in result.get("packages") or []:
            info = pkg.get("package") or {}
            name = f"{info.get('ecosystem', '?')}:{info.get('name', '?')}@{info.get('version', '?')}"
            vulns = {v.get("id"): v for v in pkg.get("vulnerabilities") or []}
            groups = pkg.get("groups") or [{"ids": [i]} for i in vulns]
            for group in groups:
                ids = group.get("ids") or []
                score = _score(group.get("max_severity"))
                if score is None:
                    scores = [
                        _score(((vulns.get(i) or {}).get("database_specific") or {}).get("severity"))
                        for i in ids
                    ]
                    known = [s for s in scores if s is not None]
                    score = max(known) if known else None
                if score is None:
                    level, detail = "warn", "severity not published: check it by hand"
                elif score >= FAIL_SCORE:
                    level, detail = "fail", f"severity {score:g}"
                else:
                    level, detail = "info", f"severity {score:g}"
                findings.append(Finding(f"{name} ({source})", ", ".join(ids), level, detail))
    return findings


def semgrep_findings(data: dict) -> list[Finding]:
    findings = []
    for item in data.get("results") or []:
        extra = item.get("extra") or {}
        severity = str(extra.get("severity", "")).upper()
        where = f"{item.get('path', '?')}:{(item.get('start') or {}).get('line', '?')}"
        message = " ".join(str(extra.get("message", "")).split())[:200]
        level = "fail" if severity == "ERROR" else "info"
        findings.append(Finding(where, item.get("check_id", "?"), level, f"{severity}: {message}"))
    return findings


def scanner_errors(kind: str, data: dict) -> list[str]:
    if kind == "semgrep":
        return [" ".join(str(e.get("message", e)).split())[:200] for e in data.get("errors") or []
                if str(e.get("level", "error")).lower() == "error"]
    return []


def evaluate(kind: str, data: dict, expect_findings: bool = False) -> tuple[int, list[str]]:
    """Return (exit code, report lines)."""
    findings = osv_findings(data) if kind == "osv" else semgrep_findings(data)
    lines = [f"[{f.level.upper()}] {f.where}  {f.ids}  {f.detail}" for f in findings]
    errors = scanner_errors(kind, data)
    lines += [f"[SCANNER ERROR] {e}" for e in errors]

    if expect_findings:
        if findings:
            lines.append(f"OK: canary scan found {len(findings)} problem(s), so the scanner works.")
            return 0, lines
        lines.append("FAILED: canary scan found nothing. The scanner or its rules are not working.")
        return 1, lines

    failing = [f for f in findings if f.level == "fail"]
    if errors:
        lines.append(f"FAILED: the {kind} scanner reported {len(errors)} error(s); results are incomplete.")
        return 1, lines
    if failing:
        lines.append(f"FAILED: {len(failing)} serious finding(s). Fix them, or see SECURITY.md for how "
                     "to record an accepted risk.")
        return 1, lines
    lines.append(f"OK: {len(findings)} finding(s), none serious enough to block.")
    return 0, lines


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("kind", choices=["osv", "semgrep"])
    parser.add_argument("results", type=Path)
    parser.add_argument("--expect-findings", action="store_true")
    args = parser.parse_args(argv)
    try:
        data = json.loads(args.results.read_text(encoding="utf-8"))
    except (OSError, json.JSONDecodeError) as exc:
        print(f"FAILED: cannot read {args.results}: {exc}")
        return 1
    code, lines = evaluate(args.kind, data, args.expect_findings)
    print("\n".join(lines))
    return code


if __name__ == "__main__":
    sys.exit(main())
