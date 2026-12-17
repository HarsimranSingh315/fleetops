#!/usr/bin/env python3
"""Checks the frontend visual evidence (PB-01).

Usage: python3 scripts/check_visual_evidence.py <manifest> <folder-or-zip>

Every file named in the manifest (one per line, '#' comments) must exist in the folder or zip, be a PNG, and
(when the name ends in -<width>.png) be at least that many pixels wide. Exit code 1 lists every problem.
Used twice in CI: on the folder after the end-to-end suite, and on the uploaded artifact after downloading it.
"""
import re
import struct
import sys
import zipfile
from pathlib import Path

PNG_SIGNATURE = b"\x89PNG\r\n\x1a\n"


def expected_names(manifest: Path) -> list[str]:
    names = []
    for line in manifest.read_text(encoding="utf-8").splitlines():
        line = line.strip()
        if line and not line.startswith("#"):
            names.append(line)
    return names


def read_files(source: Path) -> dict[str, bytes]:
    """Maps each PNG's base name to its first 32 bytes (enough for the signature and the width)."""
    found: dict[str, bytes] = {}
    if source.is_dir():
        for path in source.rglob("*.png"):
            with path.open("rb") as handle:
                found[path.name] = handle.read(32)
    elif zipfile.is_zipfile(source):
        with zipfile.ZipFile(source) as archive:
            for info in archive.infolist():
                if info.filename.endswith(".png"):
                    with archive.open(info) as handle:
                        found[Path(info.filename).name] = handle.read(32)
    return found


def problems(names: list[str], found: dict[str, bytes]) -> list[str]:
    result = []
    for name in names:
        head = found.get(name)
        if head is None:
            result.append(f"missing: {name}")
            continue
        if not head.startswith(PNG_SIGNATURE) or head[12:16] != b"IHDR":
            result.append(f"not a PNG: {name}")
            continue
        width = struct.unpack(">I", head[16:20])[0]
        wanted = re.search(r"-(\d+)\.png$", name)
        if wanted and width < int(wanted.group(1)):
            result.append(f"too narrow: {name} is {width}px wide, expected at least {wanted.group(1)}px")
    return result


def main(argv: list[str]) -> int:
    if len(argv) != 3:
        print(__doc__.strip().splitlines()[2])
        return 2
    names = expected_names(Path(argv[1]))
    found = read_files(Path(argv[2]))
    issues = problems(names, found)
    for issue in issues:
        print(issue)
    if issues:
        return 1
    print(f"visual evidence OK: {len(names)} screenshots")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv))
