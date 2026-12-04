"""Turn `mvn dependency:list` output into OSV-Scanner's own input format (SEC-09, issue #10).

OSV-Scanner reading pom.xml directly only saw our direct dependencies, not the libraries they pull
in (Tomcat, Jackson, ...). Maven knows the full list, so CI asks Maven and feeds that to the scanner:

  ./mvnw -B -q dependency:list -DoutputFile=deps.txt -DincludeScope=runtime
  python3 scripts/maven_deps_to_osv.py deps.txt maven-deps.json --min 20
  osv-scanner scan source -L osv-scanner:maven-deps.json

--min makes the step fail if suspiciously few dependencies were found, so a broken listing can't
turn into a "clean" scan.
"""

from __future__ import annotations

import argparse
import json
import re
import sys
from pathlib import Path

# groupId:artifactId:type[:classifier]:version:scope, optionally followed by " -- module ..."
LINE = re.compile(r"^\s*([\w.\-]+):([\w.\-]+):([\w.\-]+)(?::([\w.\-]+))?:([\w.\-+]+):(compile|runtime|provided|system|test|import)\b")


def parse(text: str) -> list[dict]:
    seen, packages = set(), []
    for line in text.splitlines():
        match = LINE.match(line)
        if not match:
            continue
        group, artifact, _type, _classifier, version, _scope = match.groups()
        key = (f"{group}:{artifact}", version)
        if key in seen:
            continue
        seen.add(key)
        packages.append({"package": {"name": key[0], "version": version, "ecosystem": "Maven"}})
    return sorted(packages, key=lambda p: p["package"]["name"])


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("deps_list", type=Path)
    parser.add_argument("output", type=Path)
    parser.add_argument("--min", type=int, default=1, help="fail if fewer packages than this")
    args = parser.parse_args(argv)
    try:
        packages = parse(args.deps_list.read_text(encoding="utf-8"))
    except OSError as exc:
        print(f"FAILED: cannot read {args.deps_list}: {exc}")
        return 1
    if len(packages) < args.min:
        print(f"FAILED: only {len(packages)} Maven dependencies found (expected at least {args.min}).")
        return 1
    document = {"results": [{"source": {"path": str(args.deps_list), "type": "lockfile"},
                             "packages": packages}]}
    args.output.write_text(json.dumps(document, indent=2) + "\n", encoding="utf-8")
    print(f"OK: {len(packages)} Maven dependencies written to {args.output}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
