"""Tests for maven_deps_to_osv.py (SEC-09). Run: python3 -m unittest discover -s scripts"""

import json
import tempfile
import unittest
from pathlib import Path

from maven_deps_to_osv import main, parse

SAMPLE = """
The following files have been resolved:
   org.springframework:spring-core:jar:7.0.1:compile -- module spring.core
   org.apache.tomcat.embed:tomcat-embed-core:jar:11.0.15:compile -- module org.apache.tomcat.embed.core
   io.netty:netty-transport-native-epoll:jar:linux-x86_64:4.2.1.Final:runtime
   org.postgresql:postgresql:jar:42.7.8:runtime -- module org.postgresql.jdbc
   org.postgresql:postgresql:jar:42.7.8:runtime
"""


class MavenDependencyListTest(unittest.TestCase):
    def test_SEC09_transitiveDependenciesAreListedForTheScanner(self):
        names = {p["package"]["name"]: p["package"]["version"] for p in parse(SAMPLE)}
        self.assertEqual(names["org.apache.tomcat.embed:tomcat-embed-core"], "11.0.15")
        self.assertEqual(names["io.netty:netty-transport-native-epoll"], "4.2.1.Final")
        self.assertEqual(len(names), 4)
        self.assertTrue(all(p["package"]["ecosystem"] == "Maven" for p in parse(SAMPLE)))

    def test_SEC09_tooFewMavenDependenciesFails(self):
        tmp = Path(tempfile.mkdtemp())
        (tmp / "deps.txt").write_text(SAMPLE, encoding="utf-8")
        self.assertEqual(main([str(tmp / "deps.txt"), str(tmp / "out.json"), "--min", "20"]), 1)
        self.assertFalse((tmp / "out.json").exists())

    def test_SEC09_scannerInputFileIsWritten(self):
        tmp = Path(tempfile.mkdtemp())
        (tmp / "deps.txt").write_text(SAMPLE, encoding="utf-8")
        self.assertEqual(main([str(tmp / "deps.txt"), str(tmp / "out.json"), "--min", "4"]), 0)
        data = json.loads((tmp / "out.json").read_text(encoding="utf-8"))
        self.assertEqual(len(data["results"][0]["packages"]), 4)


if __name__ == "__main__":
    unittest.main()
