import struct
import tempfile
import unittest
import zipfile
import zlib
from pathlib import Path

import check_visual_evidence as cve


def png(width: int, height: int = 2) -> bytes:
    def chunk(kind: bytes, data: bytes) -> bytes:
        return struct.pack(">I", len(data)) + kind + data + struct.pack(">I", zlib.crc32(kind + data))
    raw = b"".join(b"\x00" + b"\x00\x00\x00" * width for _ in range(height))
    return (cve.PNG_SIGNATURE + chunk(b"IHDR", struct.pack(">IIBBBBB", width, height, 8, 2, 0, 0, 0))
            + chunk(b"IDAT", zlib.compress(raw)) + chunk(b"IEND", b""))


class CheckVisualEvidenceTest(unittest.TestCase):
    def setUp(self):
        self.dir = Path(tempfile.mkdtemp())
        (self.dir / "manifest.txt").write_text("# comment\nshell-390.png\nshell-1350.png\n", encoding="utf-8")

    def run_on(self, source: Path) -> int:
        return cve.main(["x", str(self.dir / "manifest.txt"), str(source)])

    def test_folder_with_every_screenshot_passes(self):
        out = self.dir / "out" / "nested"
        out.mkdir(parents=True)
        (out / "shell-390.png").write_bytes(png(390))
        (out / "shell-1350.png").write_bytes(png(1350))
        self.assertEqual(self.run_on(self.dir / "out"), 0)

    def test_missing_screenshot_fails(self):
        out = self.dir / "out"
        out.mkdir()
        (out / "shell-390.png").write_bytes(png(390))
        self.assertEqual(self.run_on(out), 1)
        self.assertEqual(cve.problems(["shell-1350.png"], cve.read_files(out)), ["missing: shell-1350.png"])

    def test_not_a_png_or_too_narrow_fails(self):
        out = self.dir / "out"
        out.mkdir()
        (out / "shell-390.png").write_bytes(b"not an image at all, just text....")
        (out / "shell-1350.png").write_bytes(png(800))
        found = cve.read_files(out)
        self.assertEqual(cve.problems(["shell-390.png", "shell-1350.png"], found),
                         ["not a PNG: shell-390.png", "too narrow: shell-1350.png is 800px wide, expected at least 1350px"])

    def test_zip_artifact_is_checked_like_a_folder(self):
        archive = self.dir / "artifact.zip"
        with zipfile.ZipFile(archive, "w") as z:
            z.writestr("visual-evidence/shell-390.png", png(390))
            z.writestr("visual-evidence/shell-1350.png", png(1350))
        self.assertEqual(self.run_on(archive), 0)

    def test_empty_or_missing_source_fails(self):
        self.assertEqual(self.run_on(self.dir / "nothing-here"), 1)


if __name__ == "__main__":
    unittest.main()
