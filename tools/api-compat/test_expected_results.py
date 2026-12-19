#!/usr/bin/env python3
"""Self-test of expected_results.py: synthetic JUnit XML and ledger data, no server.

  python3 tools/api-compat/test_expected_results.py
"""

import contextlib
import io
import os
import sys
import tempfile
import unittest

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import expected_results as er  # noqa: E402

PKG = "com.gesaracino.cithara.servertest."
SECRET_REASON = "needs configuration reason with SECRET-REASON-TEXT"


def case_xml(cls, name, state):
    inner = {"pass": "", "skip": "<skipped message=\"x\"/>", "fail": "<failure message=\"boom\"/>",
             "error": "<error message=\"boom\"/>"}[state]
    return '<testcase name="%s" classname="%s%s">%s</testcase>' % (name, PKG, cls, inner)


class Fixture(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.results = os.path.join(self.tmp.name, "results")
        self.lists = os.path.join(self.tmp.name, "lists")
        os.makedirs(os.path.join(self.results, "junit"))
        os.makedirs(self.lists)

    def run_results(self, cases, ledger=()):
        """cases: (class, method, state) in one XML; ledger: (test, category, reason)."""
        for name in os.listdir(os.path.join(self.results, "junit")):
            os.remove(os.path.join(self.results, "junit", name))
        body = "".join(case_xml(*c) for c in cases)
        with open(os.path.join(self.results, "junit", "TEST-a.xml"), "w") as handle:
            handle.write('<?xml version="1.0"?><testsuite name="s">%s</testsuite>' % body)
        with open(os.path.join(self.results, "skip-ledger.tsv"), "w") as handle:
            handle.write("test\tserver\tcategory\treason\n")
            for test, category, reason in ledger:
                handle.write("%s\tsrv\t%s\t%s\n" % (test, category, reason))

    def write_list(self, label, rows):
        with open(os.path.join(self.lists, label + ".tsv"), "w") as handle:
            handle.write("test\texclusive\tshared\n")
            for row in rows:
                handle.write("\t".join(row) + "\n")

    def read_list(self, label):
        with open(os.path.join(self.lists, label + ".tsv")) as handle:
            return handle.read().splitlines()

    def call(self, command, mode="exclusive", label="srv"):
        out = io.StringIO()
        err = io.StringIO()
        with contextlib.redirect_stdout(out), contextlib.redirect_stderr(err):
            code = er.main([command, self.results, label, mode, "--lists-dir", self.lists])
        return code, out.getvalue() + err.getvalue()


BASE_CASES = [
    ("common.A", "passes", "pass"),
    ("common.A", "skipped", "skip"),
    ("common.B", "openOne", "pass"),
]
BASE_LEDGER = [
    ("common.A.skipped", "unsupported", SECRET_REASON),
    ("common.B.openOne", "open finding", "expected failure (F-06): AssertionError: wrong count 3"),
]
BASE_ROWS = [
    ("common.A.passes", "pass", "-"),
    ("common.A.skipped", "skip:unsupported", "-"),
    ("common.B.openOne", "open:F-06:AssertionError: wrong count", "-"),
]


class CheckTest(Fixture):
    def setUp(self):
        super().setUp()
        self.write_list("srv", BASE_ROWS)
        self.run_results(BASE_CASES, BASE_LEDGER)

    def test_a_matching_run_passes(self):
        code, out = self.call("check")
        self.assertEqual(0, code, out)
        self.assertIn("3 cases checked, 0 problems", out)

    def test_unexpected_skip(self):
        self.run_results([("common.A", "passes", "skip")] + BASE_CASES[1:],
                         BASE_LEDGER + [("common.A.passes", "not applicable", "r")])
        code, out = self.call("check")
        self.assertEqual(1, code)
        self.assertIn("FAIL common.A.passes: unexpected skip (category: not applicable)", out)

    def test_skip_category_changed(self):
        self.run_results(BASE_CASES, [("common.A.skipped", "capability not declared", "r"), BASE_LEDGER[1]])
        code, out = self.call("check")
        self.assertEqual(1, code)
        self.assertIn("skip category changed (expected unsupported, now capability not declared)", out)

    def test_a_skip_now_running_is_a_note(self):
        self.run_results([("common.A", "passes", "pass"), ("common.A", "skipped", "pass"), BASE_CASES[2]], BASE_LEDGER[1:])
        code, out = self.call("check")
        self.assertEqual(0, code, out)
        self.assertIn("NOTE common.A.skipped: now runs", out)

    def test_open_finding_fails_differently(self):
        self.run_results(BASE_CASES, [BASE_LEDGER[0],
                                      ("common.B.openOne", "open finding", "expected failure (F-06): IOException: refused")])
        code, out = self.call("check")
        self.assertEqual(1, code)
        self.assertIn("common.B.openOne: open finding fails differently", out)

    def test_open_finding_with_another_finding_id_fails(self):
        self.run_results(BASE_CASES, [BASE_LEDGER[0],
                                      ("common.B.openOne", "open finding", "expected failure (F-07): AssertionError: wrong count 3")])
        code, _ = self.call("check")
        self.assertEqual(1, code)

    def test_open_finding_signature_is_a_prefix(self):
        code, _ = self.call("check")  # expected "AssertionError: wrong count", seen "... wrong count 3"
        self.assertEqual(0, code)

    def test_an_empty_signature_matches_any(self):
        self.write_list("srv", [BASE_ROWS[0], BASE_ROWS[1], ("common.B.openOne", "open:F-06:", "-")])
        code, _ = self.call("check")
        self.assertEqual(0, code)

    def test_open_finding_fixed_is_a_note(self):
        self.run_results(BASE_CASES, [BASE_LEDGER[0],
                                      ("common.B.openOne", "open finding", "finding fixed: remove the annotation (F-06)")])
        code, out = self.call("check")
        self.assertEqual(0, code, out)
        self.assertIn("NOTE common.B.openOne: finding fixed (F-06)", out)

    def test_open_finding_that_now_passes_without_ledger_row_is_a_note(self):
        self.run_results(BASE_CASES, [BASE_LEDGER[0]])
        code, out = self.call("check")
        self.assertEqual(0, code, out)
        self.assertIn("NOTE common.B.openOne: open finding F-06 no longer fails", out)

    def test_open_finding_case_that_is_skipped_fails(self):
        self.run_results([BASE_CASES[0], BASE_CASES[1], ("common.B", "openOne", "skip")],
                         [BASE_LEDGER[0], ("common.B.openOne", "open finding", "twin case covers it")])
        code, out = self.call("check")
        self.assertEqual(1, code)
        self.assertIn("unexpected skip (category: open finding; expected open finding F-06)", out)

    def test_missing_case(self):
        self.run_results(BASE_CASES[1:], BASE_LEDGER)
        code, out = self.call("check")
        self.assertEqual(1, code)
        self.assertIn("FAIL common.A.passes: missing case", out)

    def test_unlisted_case_that_passed_is_a_note(self):
        self.run_results(BASE_CASES + [("common.C", "extra", "pass")], BASE_LEDGER)
        code, out = self.call("check")
        self.assertEqual(0, code, out)
        self.assertIn("NOTE common.C.extra: not in the list", out)

    def test_unlisted_skip_and_open_finding_fail(self):
        self.run_results(BASE_CASES + [("common.C", "s", "skip"), ("common.C", "o", "pass")],
                         BASE_LEDGER + [("common.C.s", "unsupported", "r"),
                                        ("common.C.o", "open finding", "expected failure (F-01): AssertionError: x")])
        code, out = self.call("check")
        self.assertEqual(1, code)
        self.assertIn("FAIL common.C.s: unlisted skip (category: unsupported)", out)
        self.assertIn("FAIL common.C.o: unlisted open-finding failure (F-01)", out)

    def test_failed_case_fails(self):
        for state in ("fail", "error"):
            self.run_results([("common.A", "passes", state)] + BASE_CASES[1:], BASE_LEDGER)
            code, out = self.call("check")
            self.assertEqual(1, code)
            self.assertIn("FAIL common.A.passes: case failed", out)

    def test_other_mode_column_is_not_checked_and_unrecorded_mode_fails(self):
        code, out = self.call("check", mode="shared")
        self.assertEqual(1, code)
        self.assertIn("records nothing for mode shared", out)

    def test_dash_cell_for_a_case_that_is_not_in_the_run_is_ignored(self):
        self.write_list("srv", BASE_ROWS + [("common.Z.x", "-", "pass")])
        code, out = self.call("check")
        self.assertEqual(0, code, out)
        self.assertIn("3 cases checked, 0 problems, 0 notes", out)

    def test_dash_cell_for_a_case_in_the_run_is_judged_like_an_unlisted_case(self):
        # A pass is a note; a skip and an open finding fail; a failure fails.
        self.write_list("srv", BASE_ROWS + [("common.D.p", "-", "pass"), ("common.D.s", "-", "pass"),
                                            ("common.D.o", "-", "pass"), ("common.D.f", "-", "pass")])
        self.run_results(BASE_CASES + [("common.D", "p", "pass"), ("common.D", "s", "skip"),
                                       ("common.D", "o", "pass"), ("common.D", "f", "fail")],
                         BASE_LEDGER + [("common.D.s", "unsupported", "r"),
                                        ("common.D.o", "open finding", "expected failure (F-01): AssertionError: x")])
        code, out = self.call("check")
        self.assertEqual(1, code)
        self.assertIn("NOTE common.D.p: not in the list (passed): update the list", out)
        self.assertIn("FAIL common.D.s: unlisted skip (category: unsupported)", out)
        self.assertIn("FAIL common.D.o: unlisted open-finding failure (F-01)", out)
        self.assertIn("FAIL common.D.f: case failed (not in the list)", out)

    def test_dash_cell_for_a_case_that_passed_is_only_a_note(self):
        self.write_list("srv", BASE_ROWS + [("common.D.p", "-", "pass")])
        self.run_results(BASE_CASES + [("common.D", "p", "pass")], BASE_LEDGER)
        code, out = self.call("check")
        self.assertEqual(0, code, out)
        self.assertIn("NOTE common.D.p: not in the list (passed)", out)

    def test_no_reason_or_secret_is_printed(self):
        self.run_results([("common.A", "passes", "skip")] + BASE_CASES[1:],
                         BASE_LEDGER + [("common.A.passes", "needs configuration", SECRET_REASON)])
        _, out = self.call("check")
        self.assertNotIn("SECRET-REASON-TEXT", out)

    def test_a_skip_without_a_ledger_row_is_unrecorded(self):
        self.run_results([("common.A", "passes", "skip")] + BASE_CASES[1:], BASE_LEDGER)
        _, out = self.call("check")
        self.assertIn("category: unrecorded", out)

    def test_no_list_is_exit_2(self):
        code, out = self.call("check", label="nolist")
        self.assertEqual(2, code)
        self.assertIn("no list for nolist", out)

    def test_usage_errors_are_exit_2(self):
        self.assertEqual(2, self.call("check", mode="bogus")[0])
        self.assertEqual(2, self.call("check", label="../x")[0])
        with contextlib.redirect_stderr(io.StringIO()):
            self.assertEqual(2, er.main(["check", self.results]))
        with contextlib.redirect_stdout(io.StringIO()):
            self.assertEqual(2, er.main(["check", os.path.join(self.tmp.name, "nowhere"), "srv", "exclusive",
                                         "--lists-dir", self.lists]))

    def test_empty_results_fail(self):
        self.run_results([], [])
        code, out = self.call("check")
        self.assertEqual(1, code)
        self.assertIn("no test results", out)

    def test_nested_class_names_keep_their_dollar(self):
        self.write_list("srv", [("support.S$Inner.m", "pass", "-")])
        self.run_results([("support.S$Inner", "m", "pass")], [])
        self.assertEqual(0, self.call("check")[0])


class WriteTest(Fixture):
    def test_write_creates_a_sorted_list_that_check_accepts(self):
        self.run_results(BASE_CASES, BASE_LEDGER)
        code, _ = self.call("write")
        self.assertEqual(0, code)
        self.assertEqual(
            ["test\texclusive\tshared",
             "common.A.passes\tpass\t-",
             "common.A.skipped\tskip:unsupported\t-",
             "common.B.openOne\topen:F-06:AssertionError: wrong count 3\t-"],
            self.read_list("srv"))
        self.assertEqual(0, self.call("check")[0])

    def test_write_merges_two_modes(self):
        self.run_results(BASE_CASES, BASE_LEDGER)
        self.call("write", mode="exclusive")
        shared_cases = [("common.A", "passes", "pass"), ("common.A", "skipped", "skip"), ("common.D", "exclusiveOnly", "skip")]
        self.run_results(shared_cases, [("common.A.skipped", "unsupported", "r"),
                                        ("common.D.exclusiveOnly", "needs configuration", "runs only in an exclusive run")])
        self.assertEqual(0, self.call("write", mode="shared")[0])
        self.assertEqual(
            ["test\texclusive\tshared",
             "common.A.passes\tpass\tpass",
             "common.A.skipped\tskip:unsupported\tskip:unsupported",
             "common.B.openOne\topen:F-06:AssertionError: wrong count 3\t-",
             "common.D.exclusiveOnly\t-\tskip:needs configuration"],
            self.read_list("srv"))
        self.assertEqual(0, self.call("check", mode="shared")[0])
        # the shared run lacks B, which the exclusive column lists: missing case
        code, out = self.call("check", mode="exclusive")
        self.assertEqual(1, code)
        self.assertIn("FAIL common.B.openOne: missing case", out)

    def test_write_keeps_a_failing_case_out_and_warns(self):
        self.run_results([("common.A", "passes", "fail")] + BASE_CASES[1:], BASE_LEDGER)
        code, out = self.call("write")
        self.assertEqual(0, code)
        self.assertIn("WARNING common.A.passes: case failed", out)
        self.assertNotIn("common.A.passes", "\n".join(self.read_list("srv")))
        self.assertEqual(1, self.call("check")[0])  # the failure is still reported

    def test_write_drops_a_case_that_is_gone_from_the_only_recorded_mode(self):
        self.run_results(BASE_CASES, BASE_LEDGER)
        self.call("write")
        self.run_results(BASE_CASES[:2], BASE_LEDGER[:1])
        self.call("write")
        self.assertNotIn("common.B.openOne", "\n".join(self.read_list("srv")))

    def test_write_records_a_fixed_finding_as_pass(self):
        self.run_results(BASE_CASES, [BASE_LEDGER[0], ("common.B.openOne", "open finding",
                                                      "finding fixed: remove the annotation (F-06)")])
        self.call("write")
        self.assertIn("common.B.openOne\tpass\t-", self.read_list("srv"))

    def test_write_keeps_a_trimmed_open_cell_that_still_matches(self):
        self.run_results(BASE_CASES, BASE_LEDGER)
        self.write_list("srv", [("common.A.passes", "pass", "-"), ("common.A.skipped", "skip:unsupported", "-"),
                                ("common.B.openOne", "open:F-06:AssertionError: wrong", "-")])
        code, out = self.call("write")
        self.assertEqual(0, code)
        self.assertIn("common.B.openOne\topen:F-06:AssertionError: wrong\t-", self.read_list("srv"))
        self.assertNotIn("REPLACED", out)
        self.assertEqual(0, self.call("check")[0])

    def test_write_keeps_a_trimmed_open_cell_with_an_empty_signature(self):
        self.run_results(BASE_CASES, BASE_LEDGER)
        self.write_list("srv", [("common.B.openOne", "open:F-06:", "-")])
        self.call("write")
        self.assertIn("common.B.openOne\topen:F-06:\t-", self.read_list("srv"))

    def test_write_replaces_a_trimmed_open_cell_that_no_longer_matches(self):
        for old in ("open:F-07:AssertionError: wrong", "open:F-06:IOException: other"):
            self.run_results(BASE_CASES, BASE_LEDGER)
            self.write_list("srv", [("common.B.openOne", old, "-")])
            code, out = self.call("write")
            self.assertEqual(0, code)
            self.assertIn("common.B.openOne\topen:F-06:AssertionError: wrong count 3\t-", self.read_list("srv"))
            self.assertIn("REPLACED common.B.openOne: open-finding cell of exclusive replaced", out)
            self.assertNotIn("wrong count", out)
            self.assertNotIn("IOException", out)

    def test_write_does_not_report_an_identical_open_cell_and_only_touches_its_mode(self):
        self.run_results(BASE_CASES, BASE_LEDGER)
        self.write_list("srv", [("common.B.openOne", "open:F-06:AssertionError: wrong count 3", "open:F-06:keep")])
        code, out = self.call("write")
        self.assertNotIn("REPLACED", out)
        self.assertIn("common.B.openOne\topen:F-06:AssertionError: wrong count 3\topen:F-06:keep", self.read_list("srv"))

    def test_write_replaces_a_pass_or_skip_cell_without_a_replaced_line(self):
        self.run_results(BASE_CASES, BASE_LEDGER)
        self.write_list("srv", [("common.B.openOne", "pass", "-")])
        _, out = self.call("write")
        self.assertNotIn("REPLACED", out)
        self.assertIn("common.B.openOne\topen:F-06:AssertionError: wrong count 3\t-", self.read_list("srv"))


if __name__ == "__main__":
    unittest.main(verbosity=2)
