"""Tests for check_scan_results.py (SEC-09). Run: python3 -m unittest discover -s scripts"""

import json
import tempfile
import unittest
from pathlib import Path

from check_scan_results import evaluate, main


def osv(*packages):
    return {"results": [{"source": {"path": "/src/apps/web/package-lock.json"}, "packages": list(packages)}]}


def pkg(name, groups=None, vulns=None):
    entry = {"package": {"name": name, "version": "1.0.0", "ecosystem": "npm"},
             "vulnerabilities": vulns or []}
    if groups is not None:
        entry["groups"] = groups
    return entry


def ghsa(vid, label):
    return {"id": vid, "database_specific": {"severity": label}}


def semgrep(*severities, errors=None):
    return {"results": [{"check_id": f"rule.{i}", "path": "A.java", "start": {"line": i},
                         "extra": {"severity": s, "message": "risky"}} for i, s in enumerate(severities)],
            "errors": errors or []}


class OsvCheckTest(unittest.TestCase):
    def test_SEC09_noVulnerabilitiesPasses(self):
        self.assertEqual(evaluate("osv", {"results": []})[0], 0)

    def test_SEC09_criticalVulnerabilityFailsCi(self):
        data = osv(pkg("minimist", [{"ids": ["GHSA-1"], "max_severity": "9.8"}], [{"id": "GHSA-1"}]))
        self.assertEqual(evaluate("osv", data)[0], 1)

    def test_SEC09_highVulnerabilityFailsCi(self):
        data = osv(pkg("a", [{"ids": ["GHSA-2"], "max_severity": "7.0"}]))
        self.assertEqual(evaluate("osv", data)[0], 1)

    def test_SEC09_mediumVulnerabilityIsReportedButPasses(self):
        code, lines = evaluate("osv", osv(pkg("a", [{"ids": ["GHSA-3"], "max_severity": "5.3"}])))
        self.assertEqual(code, 0)
        self.assertTrue(any("GHSA-3" in line for line in lines))

    def test_SEC09_severityWordUsedWhenNoScore(self):
        data = osv(pkg("a", [{"ids": ["GHSA-4"]}], [ghsa("GHSA-4", "CRITICAL")]))
        self.assertEqual(evaluate("osv", data)[0], 1)

    def test_SEC09_missingGroupsStillChecksEachVulnerability(self):
        data = osv(pkg("a", None, [ghsa("GHSA-5", "HIGH")]))
        self.assertEqual(evaluate("osv", data)[0], 1)

    def test_SEC09_unknownSeverityWarnsButPasses(self):
        code, lines = evaluate("osv", osv(pkg("a", [{"ids": ["OSV-6"]}], [{"id": "OSV-6"}])))
        self.assertEqual(code, 0)
        self.assertTrue(any(line.startswith("[WARN]") for line in lines))

    def test_SEC09_canaryWithFindingsPasses(self):
        data = osv(pkg("a", [{"ids": ["GHSA-7"], "max_severity": "9.8"}]))
        self.assertEqual(evaluate("osv", data, expect_findings=True)[0], 0)

    def test_SEC09_canaryWithNoFindingsFails(self):
        self.assertEqual(evaluate("osv", {"results": []}, expect_findings=True)[0], 1)


class SemgrepCheckTest(unittest.TestCase):
    def test_SEC09_errorFindingFailsCi(self):
        self.assertEqual(evaluate("semgrep", semgrep("WARNING", "ERROR"))[0], 1)

    def test_SEC09_warningFindingsAreReportedButPass(self):
        code, lines = evaluate("semgrep", semgrep("WARNING", "INFO"))
        self.assertEqual(code, 0)
        self.assertEqual(sum(line.startswith("[INFO]") for line in lines), 2)

    def test_SEC09_scannerErrorFailsCi(self):
        data = semgrep(errors=[{"level": "error", "message": "rules could not be downloaded"}])
        self.assertEqual(evaluate("semgrep", data)[0], 1)

    def test_SEC09_scannerWarningDoesNotFail(self):
        data = semgrep(errors=[{"level": "warn", "message": "skipped a large file"}])
        self.assertEqual(evaluate("semgrep", data)[0], 0)

    def test_SEC09_canaryWithNoFindingsFails(self):
        self.assertEqual(evaluate("semgrep", semgrep(), expect_findings=True)[0], 1)


class CommandLineTest(unittest.TestCase):
    def test_SEC09_unreadableResultsFileFails(self):
        path = Path(tempfile.mkdtemp()) / "missing.json"
        self.assertEqual(main(["osv", str(path)]), 1)

    def test_SEC09_resultsFileIsRead(self):
        path = Path(tempfile.mkdtemp()) / "osv.json"
        path.write_text(json.dumps({"results": []}), encoding="utf-8")
        self.assertEqual(main(["osv", str(path)]), 0)


if __name__ == "__main__":
    unittest.main()
