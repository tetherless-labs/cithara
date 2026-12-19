#!/usr/bin/env python3
"""Self-test of media3-contract-report.py with fixture JUnit XML. Run: python3 -m unittest tools/ci/test_media3_contract_report.py
or python3 tools/ci/test_media3_contract_report.py. Standard library only."""
import contextlib
import importlib.util
import io
import os
import tempfile
import unittest

HERE = os.path.dirname(os.path.abspath(__file__))
spec = importlib.util.spec_from_file_location("report", os.path.join(HERE, "media3-contract-report.py"))
report = importlib.util.module_from_spec(spec)
spec.loader.exec_module(report)

PKG = "com.gesaracino.cithara.media3contract"
KNOWN_MSG = "KNOWN UPSTREAM DEFECT UD-1 (https://example.org/issue; Media3 1.9.2): fatal error not reported — error:sentence 503/1 is missing after -1 in []"
XML = """<?xml version="1.0" encoding="UTF-8"?>
<testsuite name="%(pkg)s.Fixture" tests="4" skipped="1" failures="1">
  <testcase classname="%(pkg)s.Fixture" name="known"><skipped message="%(known)s"/></testcase>
  <testcase classname="%(pkg)s.Fixture" name="unexpectedPass"/>
  <testcase classname="%(pkg)s.Fixture" name="unlistedPass"/>
  <testcase classname="%(pkg)s.Fixture" name="blocking"><failure message="the :remote controller connected">trace</failure></testcase>
  <system-out><![CDATA[
MEDIA3-CONTRACT UNEXPECTED-PASS id=UD-1 test=Fixture#unexpectedPass media3=1.9.2 issue=https://example.org/issue
MEDIA3-CONTRACT PASS-ON-UNLISTED-VERSION id=UD-1 test=Fixture#unlistedPass media3=2.0.0 issue=https://example.org/issue
]]></system-out>
</testsuite>
""" % {"pkg": PKG, "known": KNOWN_MSG}


class ReportTest(unittest.TestCase):
    def run_report(self):
        with tempfile.TemporaryDirectory() as tmp:
            results = os.path.join(tmp, "test-results", "testFullDebugUnitTest")
            os.makedirs(results)
            with open(os.path.join(results, "TEST-fixture.xml"), "w", encoding="utf-8") as f:
                f.write(XML)
            out = io.StringIO()
            env = dict(os.environ)
            os.environ.pop("GITHUB_STEP_SUMMARY", None)
            try:
                with contextlib.redirect_stdout(out):
                    code = report.main(["report", os.path.join(tmp, "test-results")])
            finally:
                os.environ.clear()
                os.environ.update(env)
        return code, out.getvalue()

    def test_every_category_is_reported_and_the_exit_code_is_zero(self):
        code, text = self.run_report()
        self.assertEqual(0, code)
        self.assertIn("| Fixture#known | UD-1 |", text)
        self.assertIn("| Fixture#unexpectedPass | UD-1 |", text)
        self.assertIn("| Fixture#unlistedPass | UD-1 |", text)
        self.assertIn("| Fixture#blocking | the :remote controller connected |", text)

    def test_one_warning_per_known_failure_unexpected_pass_and_unlisted_pass(self):
        _, text = self.run_report()
        warnings = [l for l in text.splitlines() if l.startswith("::warning")]
        self.assertEqual(3, len(warnings), warnings)
        self.assertTrue(any("Known upstream defect::UD-1 Fixture#known" in w for w in warnings))
        self.assertTrue(any("unexpected pass::UD-1 Fixture#unexpectedPass" in w for w in warnings))
        self.assertTrue(any("unlisted version::UD-1 Fixture#unlistedPass passed on Media3 2.0.0" in w for w in warnings))

    def test_a_blocking_failure_is_listed_without_a_warning(self):
        _, text = self.run_report()
        self.assertFalse(any(l.startswith("::warning") and "blocking" in l for l in text.splitlines()))


if __name__ == "__main__":
    unittest.main()
