"""Tests for check_traceability.py (CR-23). Run: python3 -m unittest discover -s scripts"""

import tempfile
import unittest
from pathlib import Path

from check_traceability import HEADER, check

SOURCE_TEXT = "Requirements: SEC-02 and PLT-01 and CR-23."


class TraceabilityCheckTest(unittest.TestCase):
    def setUp(self):
        self.tmp = Path(tempfile.mkdtemp())
        self.source = self.tmp / "srs.md"
        self.source.write_text(SOURCE_TEXT, encoding="utf-8")

    def run_check(self, *rows):
        path = self.tmp / "traceability.csv"
        path.write_text("\n".join([",".join(HEADER), *rows]) + "\n", encoding="utf-8")
        return check(path, [self.source], "v0.1")

    def test_CR23_validRowsPass(self):
        problems = self.run_check(
            "SEC-02,v0.1,5,FND-08,,,planned,note",
            "PLT-01,v0.1,4,#12,PLT01_createsOrganization,https://github.com/x/y/actions/runs/1,verified,",
        )
        self.assertEqual([], problems)

    def test_CR23_unknownRequirementFails(self):
        problems = self.run_check("DSP-99,v0.1,1,FND-01,,,planned,")
        self.assertTrue(any("not found" in p for p in problems))

    def test_CR23_duplicateFails(self):
        problems = self.run_check("SEC-02,v0.1,5,FND-08,,,planned,", "SEC-02,v0.1,5,FND-08,,,planned,")
        self.assertTrue(any("duplicate" in p for p in problems))

    def test_CR23_currentReleaseWithoutIssueFails(self):
        problems = self.run_check("SEC-02,v0.1,5,,,,planned,")
        self.assertTrue(any("must name an issue" in p for p in problems))

    def test_CR23_verifiedWithoutEvidenceFails(self):
        problems = self.run_check("SEC-02,v0.1,5,FND-08,SEC02_x,,verified,")
        self.assertTrue(any("evidence" in p for p in problems))

    def test_CR23_testIdMustStartWithRequirement(self):
        problems = self.run_check("SEC-02,v0.1,5,FND-08,PLT01_wrong,,in_progress,")
        self.assertTrue(any("must start with SEC02_" in p for p in problems))

    def test_CR23_badHeaderFails(self):
        path = self.tmp / "bad.csv"
        path.write_text("id,release\nSEC-02,v0.1\n", encoding="utf-8")
        self.assertTrue(check(path, [self.source], "v0.1")[0].startswith("header"))


if __name__ == "__main__":
    unittest.main()
