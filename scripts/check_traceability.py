#!/usr/bin/env python3
"""Check docs/requirements/traceability.csv (CR-23).

Rules:
  * the header matches the agreed columns;
  * every requirement ID appears in the SRS or the planning pack, and appears only once;
  * release and status use known values;
  * rows in the current release name an issue;
  * in_progress rows name an issue; verified rows also list test IDs and an evidence link;
  * test IDs start with the requirement ID without its dash (e.g. SEC02_...).

Exit code 0 when clean, 1 when any rule fails. Uses only the Python standard library.
"""

from __future__ import annotations

import csv
import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
CSV_PATH = ROOT / "docs" / "requirements" / "traceability.csv"
SOURCES = [
    ROOT / "docs" / "requirements" / "srs-v2.4.md",
    ROOT / "docs" / "requirements" / "planning-pack-g0-v0.1.md",
]

CURRENT_RELEASE = "v0.1"
HEADER = ["requirement_id", "release", "epic", "issue", "test_ids", "evidence", "status", "notes"]
RELEASES = {"G0", "v0.1", "v0.2", "v0.3", "v0.4", "v0.5", "v0.6", "v0.7", "v1.0", "2.x", "3.x", "4.x"}
STATUSES = {"planned", "in_progress", "verified", "deferred"}
ID_PATTERN = re.compile(r"^[A-Z]{1,4}-\d{2}$")
ISSUE_PATTERN = re.compile(r"^(FND-\d{2}|#\d+)$")


def check(csv_path: Path = CSV_PATH, sources: list[Path] | None = None,
          current_release: str = CURRENT_RELEASE) -> list[str]:
    """Return a list of problems; an empty list means the file is valid."""
    sources = SOURCES if sources is None else sources
    problems: list[str] = []
    if not csv_path.exists():
        return [f"{csv_path} not found"]

    known_text = "\n".join(p.read_text(encoding="utf-8") for p in sources if p.exists())

    with csv_path.open(newline="", encoding="utf-8") as handle:
        reader = csv.reader(handle)
        rows = list(reader)

    if not rows:
        return ["traceability.csv is empty"]
    if rows[0] != HEADER:
        return [f"header must be {','.join(HEADER)}; found {','.join(rows[0])}"]

    seen: set[str] = set()
    for number, raw in enumerate(rows[1:], start=2):
        if len(raw) != len(HEADER):
            problems.append(f"line {number}: expected {len(HEADER)} columns, found {len(raw)}")
            continue
        row = dict(zip(HEADER, (value.strip() for value in raw)))
        req = row["requirement_id"]
        where = f"line {number} ({req or 'no id'})"

        if not ID_PATTERN.match(req):
            problems.append(f"{where}: requirement_id must look like SEC-02")
        elif req in seen:
            problems.append(f"{where}: duplicate requirement_id")
        elif not re.search(rf"\b{re.escape(req)}\b", known_text):
            problems.append(f"{where}: not found in the SRS or the planning pack")
        seen.add(req)

        if row["release"] not in RELEASES:
            problems.append(f"{where}: unknown release '{row['release']}'")
        if row["status"] not in STATUSES:
            problems.append(f"{where}: status must be one of {', '.join(sorted(STATUSES))}")

        issues = [i for i in row["issue"].split(";") if i]
        for issue in issues:
            if not ISSUE_PATTERN.match(issue):
                problems.append(f"{where}: issue '{issue}' must look like FND-08 or #12")
        needs_issue = row["release"] == current_release or row["status"] in {"in_progress", "verified"}
        if needs_issue and not issues:
            problems.append(f"{where}: rows in {current_release} or in progress must name an issue")

        tests = [t for t in row["test_ids"].split(";") if t]
        prefix = req.replace("-", "") + "_"
        for test in tests:
            if not test.startswith(prefix):
                problems.append(f"{where}: test '{test}' must start with {prefix}")
        if row["status"] == "verified":
            if not tests:
                problems.append(f"{where}: verified rows need test_ids")
            if not row["evidence"].startswith("https://"):
                problems.append(f"{where}: verified rows need an https evidence link")

    return problems


def main() -> int:
    problems = check()
    if problems:
        print(f"traceability.csv: {len(problems)} problem(s)")
        for problem in problems:
            print(f"  - {problem}")
        return 1
    with CSV_PATH.open(encoding="utf-8") as handle:
        count = sum(1 for _ in handle) - 1
    print(f"traceability.csv: OK ({count} requirements checked)")
    return 0


if __name__ == "__main__":
    sys.exit(main())
