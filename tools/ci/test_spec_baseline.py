#!/usr/bin/env python3
"""Self-test of spec_baseline.py: a made-up tree and made-up results in a temporary folder, no Gradle, no network.
One case reads the real ci.yml.

  python3 -B -m unittest tools/ci/test_spec_baseline.py

It shows that the check still fails for each way of weakening the baseline.
"""

import contextlib
import datetime
import glob
import io
import os
import re
import shutil
import subprocess
import sys
import tempfile
import unittest
from unittest import mock
from xml.sax.saxutils import quoteattr

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import spec_baseline as sb  # noqa: E402

PKG = "com.gesaracino.cithara"
SOURCE = "app/src/%s/java/com/gesaracino/cithara/%s"
SPECS = "docs/testing/specifications/"
ALL = ("full", "libre", "play")


def block(identifier="BS-003-001", title="A refused change is kept", rule="[003-1](../../adr.md)",
          state="Compliant", coverage="Adequate", open_work="none", scenarios="`AlphaTest`",
          then="- the change is listed.", after=""):
    return ("### %s: %s\n\n| | |\n| --- | --- |\n| **Rule** | %s |\n| **State** | %s |\n| **Coverage** | %s |\n"
            "| **Open work** | %s |\n| **Scenarios** | %s |\n\n**Given**\n- a saved change.\n\n**When**\n"
            "- the server refuses it.\n\n**Then**\n%s\n%s\n" % (identifier, title, rule, state, coverage, open_work,
                                                                scenarios, then, after))


ALPHA = """package com.gesaracino.cithara

import org.junit.Test

// @Test fun inAComment() {}
/* class Ghost { /* nested */ @Test fun ghost() {} } */
class AlphaTest {
    private val text = "a brace } and ${listOf("{", '}').joinToString { "}" }} @Test fun inAString()"
    private val raw = \"\"\"@Test fun inARawString() { \"\"\"

    @Test
    fun keeps() {
        assertEquals(1, 1)
    }

    @Test(expected = IllegalStateException::class)
    fun <T> refuses() = assertTrue(true)

    fun helper() = Unit
}
"""


class Tree(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = os.path.join(self.temp.name, "tree")
        self.results_dir = os.path.join(self.root, "app/build/test-results")
        environment = mock.patch.dict(os.environ)
        environment.start()
        self.addCleanup(environment.stop)
        os.environ.pop("GITHUB_STEP_SUMMARY", None)
        self.write("docs/architecture/decisions/ADR-003-x.md", "| **003-1** | A rule |\n")
        self.write("docs/testing/adr.md", "a decision\n")
        self.write("docs/adr.md", "a decision\n")
        self.write("docs/testing/REGRESSION_COVERAGE.md", "| **RC-01** | Something is not tested | 003-9 |\n")
        self.write(SOURCE % ("test", "AlphaTest.kt"), ALPHA)
        self.specs({"BS-003-001": block()})

    # -- the tree ------------------------------------------------------------------------------------------------------

    def path(self, name):
        return os.path.join(self.root, name)

    def write(self, name, text):
        os.makedirs(os.path.dirname(self.path(name)), exist_ok=True)
        with open(self.path(name), "w", encoding="utf-8") as handle:
            handle.write(text)

    def read(self, name):
        with open(self.path(name), encoding="utf-8") as handle:
            return handle.read()

    def change(self, name, old, new):
        text = self.read(name)
        self.assertIn(old, text)
        self.write(name, text.replace(old, new))

    def specs(self, blocks):
        """blocks: {identifier: text}; replaces the specification files, not the two tables."""
        for name in glob.glob(self.path(SPECS + "*.md")):
            os.remove(name)
        files = {}
        for identifier, text in blocks.items():
            name = "other-decisions.md" if identifier[3:6] == "000" else "ADR-%s.md" % identifier[3:6]
            files.setdefault(name, []).append(text)
        for name, texts in files.items():
            self.write(SPECS + name, "# Specifications\n\nSome words.\n\n" + "\n".join(texts))

    def results(self, cases, flavours=ALL):
        """cases: (class, case name, state or skip message); replaces the result folders."""
        shutil.rmtree(self.results_dir, ignore_errors=True)
        for flavour in flavours:
            suites = {}
            for cls, name, state in cases:
                inner = {"passed": "", "failed": '<failure message="boom"/>', "error": '<error message="boom"/>',
                         "ignored": "<skipped/>"}.get(state)
                if inner is None:
                    inner = "<skipped message=%s/>" % quoteattr("org.junit.AssumptionViolatedException: " + state)
                suites.setdefault(cls, []).append('<testcase name=%s classname=%s>%s</testcase>'
                                                  % (quoteattr(name), quoteattr(PKG + "." + cls), inner))
            folder = "app/build/test-results/test%sDebugUnitTest/" % flavour.capitalize()
            os.makedirs(self.path(folder), exist_ok=True)
            for cls, lines in suites.items():
                self.write(folder + "TEST-%s.xml" % cls, "<testsuite>%s</testsuite>" % "".join(lines))

    def mark(self, annotation='KnownDeviation("BS-003-001", "not listed")'):
        """AlphaTest with this marker on refuses, or without one."""
        marker = "    @%s\n" % annotation if annotation else ""
        self.write(SOURCE % ("test", "AlphaTest.kt"),
                   ALPHA.replace("    @Test(expected", marker + "    @Test(expected"))

    PASSING = (("AlphaTest", "keeps", "passed"), ("AlphaTest", "refuses", "passed"))

    # -- running -------------------------------------------------------------------------------------------------------

    def run_check(self, *arguments):
        out, err = io.StringIO(), io.StringIO()
        with contextlib.redirect_stdout(out), contextlib.redirect_stderr(err):
            try:
                code = sb.main(list(arguments), root=self.root)
            except SystemExit as stop:
                code = stop.code
        return code, out.getvalue() + err.getvalue()

    def check(self, code, *arguments, **expected):
        found, output = self.run_check(*arguments)
        self.assertEqual(code, found, output)
        for text in expected.get("has", ()):
            self.assertIn(text, output)
        for text in expected.get("lacks", ()):
            self.assertNotIn(text, output)
        return output

    def accept(self, *arguments, **expected):
        return self.check(0, "accept", *arguments, **expected)


class StaticTest(Tree):
    def test_passing_control(self):
        self.accept(has=("ADDED BS-003-001",))
        self.check(0, "static", has=("static check passed: 1 specification(s), 1 test class(es)",
                                     "does not prove the entry behind them"))
        self.assertIn("\tkeeps refuses", self.read(SPECS + "scenarios.tsv"))

    def test_tables_missing(self):
        self.check(1, "static", has=("run `accept`",))

    def test_no_specification_at_all(self):
        self.accept()
        self.specs({})
        self.check(1, "static", has=("no specification found",))

    def test_deleted_method(self):
        self.accept()
        self.change(SOURCE % ("test", "AlphaTest.kt"), "@Test\n    fun keeps()", "fun unused()")
        self.check(1, "static", has=("SCENARIO LOST AlphaTest#keeps",))

    def test_renamed_method(self):
        self.accept()
        self.change(SOURCE % ("test", "AlphaTest.kt"), "fun keeps()", "fun keepsIt()")
        self.check(1, "static", has=("SCENARIO LOST AlphaTest#keeps", "note: SCENARIO ADDED AlphaTest#keepsIt"))

    def test_renamed_named_method(self):
        self.specs({"BS-003-001": block(scenarios="`AlphaTest#keeps`")})
        self.accept()
        self.change(SOURCE % ("test", "AlphaTest.kt"), "fun keeps()", "fun keepsIt()")
        self.check(1, "static", has=("MISSING METHOD AlphaTest#keeps (named by BS-003-001)",))

    def test_new_method_in_a_named_class_is_only_a_note(self):
        self.accept()
        self.change(SOURCE % ("test", "AlphaTest.kt"), "    fun helper()", "    @Test fun more() {}\n    fun helper()")
        self.check(0, "static", has=("note: SCENARIO ADDED AlphaTest#more",))

    def test_missing_class_and_missing_method(self):
        self.specs({"BS-003-001": block(scenarios="`GoneTest`, `AlphaTest#helper`, `AlphaTest#inAString`")})
        self.check(1, "static", has=("MISSING CLASS GoneTest", "MISSING METHOD AlphaTest#helper",
                                     "MISSING METHOD AlphaTest#inAString"))

    def test_what_stands_in_comments_is_no_class(self):
        self.specs({"BS-003-001": block(scenarios="`Ghost`")})
        self.check(1, "static", has=("MISSING CLASS Ghost",))

    def test_classes_in_other_files_java_inherited_nested(self):
        self.write(SOURCE % ("test", "Bases.kt"),
                   "package com.gesaracino.cithara\nabstract class Base {\n    @Test fun inherited() {}\n}\n"
                   "class ChildTest : Base() {\n    @Test\n    fun own() = runTest { }\n}\n"
                   "@RunWith(Enclosed::class)\nclass OuterTest {\n    @RunWith(Parameterized::class)\n"
                   "    class Inner(private val a: Int) {\n        @Test fun nested() {}\n"
                   "        companion object {\n            @JvmStatic fun rows() = listOf(1)\n        }\n    }\n}\n")
        self.write(SOURCE % ("test", "JavaTest.java"),
                   "package com.gesaracino.cithara;\npublic class JavaTest extends Base {\n"
                   "  private final Class<?> k = JavaTest.class;\n"
                   "  @Test\n  @Config(sdk = {30})\n  public void inJava() throws Exception {\n    foo(\"}\");\n  }\n"
                   "  public void helper() {}\n}\n")
        self.specs({"BS-003-001": block(scenarios="`ChildTest`, `OuterTest`, `JavaTest`")})
        self.accept()
        table = self.read(SPECS + "scenarios.tsv")
        self.assertIn("ChildTest\ttest\t-\tinherited own\t-\n", table)
        self.assertIn("OuterTest\ttest\t-\tnested\t-\n", table)
        self.assertIn("JavaTest\ttest\t-\tinJava inherited\t-\n", table)
        self.check(0, "static")
        self.results([("ChildTest", "inherited", "passed"), ("ChildTest", "own", "passed"),
                      ("OuterTest$Inner", "nested[0]", "passed"), ("JavaTest", "inJava", "passed"),
                      ("JavaTest", "inherited", "passed")])
        self.check(0, "results", has=("| Passed (test cases, counted per flavour) | 15 |",))

    def test_two_classes_of_one_name_or_a_class_without_tests(self):
        self.write(SOURCE % ("test", "Bases.kt"), "package com.gesaracino.cithara\nclass Helper {\n"
                                                  "    fun help() {}\n}\n")
        self.write(SOURCE % ("test", "other/AlphaTest.kt"), "package com.gesaracino.cithara.other\n"
                                                            "class AlphaTest { @Test fun x() {} }\n")
        self.specs({"BS-003-001": block(scenarios="`Helper`, `AlphaTest`")})
        self.check(1, "static", has=("MISSING CLASS AlphaTest (named by BS-003-001)", "found 2",
                                     "MISSING CLASS Helper (named by BS-003-001)", "found 1"))

    def test_changed_sentence(self):
        self.accept()
        self.change(SPECS + "ADR-003.md", "the change is listed.", "the change may be listed.")
        self.check(1, "static", has=("REWORDED BS-003-001",))

    def test_changed_title_and_rule_but_not_wrapping(self):
        self.accept()
        self.change(SPECS + "ADR-003.md", "the change is listed.", "the change\n  is listed.")
        self.check(0, "static")
        self.change(SPECS + "ADR-003.md", "A refused change is kept", "A refused change is dropped")
        self.check(1, "static", has=("REWORDED BS-003-001",))

    def test_changed_sentence_in_the_optional_parts(self):
        parts = ("\n**Postconditions:** the change is still saved.\n\n**Failure and recovery:**\n"
                 "- Retry sends it again.\n\n**Limits:** not for a play.\n")
        self.specs({"BS-003-001": block(after=parts)})
        self.accept()
        self.check(0, "static")
        for old, new in (("Retry sends it again.", "Retry may send it again."),
                         ("is still saved.", "is dropped."), ("not for a play.", "not for a like.")):
            self.change(SPECS + "ADR-003.md", old, new)
            self.check(1, "static", has=("REWORDED BS-003-001",))
            self.change(SPECS + "ADR-003.md", new, old)

    def test_format(self):
        for text, message in (
                (block(after="\n**Exceptions:** none.\n"), "unknown heading '**Exceptions:** none.'"),
                (block(after="\n**Notes**\n- one\n"), "unknown heading '**Notes**'"),
                (block().replace("**When**\n- the server refuses it.\n", ""), "**When** is missing, empty or not a list"),
                (block().replace("**Given**", "Some words.\n\n**Given**"), "text outside a section"),
                (block().replace("- a saved change.\n", ""), "**Given** is missing, empty or not a list"),
                (block(after="\n**Limits:** one.\n\n**Postconditions:** two.\n"), "out of order"),
                (block().replace("| **Coverage** | Adequate |\n", ""), "the table must be"),
                (block(rule="An approved text"), "Rule needs a link"),
                (block(state="Mostly compliant"), "unknown State"),
                (block(state="Compliant, more or less"), "unknown State"),
                (block(coverage="Good"), "unknown Coverage"),
                (block(scenarios="AlphaTest"), "cannot read the scenarios"),
                (block(scenarios="`AlphaTest` `AlphaTest`"), "cannot read the scenarios"),
                (block(scenarios="Gap:"), "cannot read the scenarios"),
                (block(scenarios=""), "cannot read the scenarios"),
                (block().replace("### BS-003-001: ", "### BS-003-001 - "), "not `### BS-nnn-nnn: Title`"),
                (block(rule="[003-7](../../adr.md)"), "no ADR holds the invariant 003-7"),
                (block(rule="[003-1](../../gone.md)"), "leads to no file")):
            with self.subTest(message):
                self.specs({"BS-003-001": text})
                self.check(1, "static", has=(message,))

    def test_a_decision_of_the_maintainer_needs_no_link(self):
        self.specs({"BS-003-001": block(),
                    "BS-000-001": block("BS-000-001", rule="Decided by the maintainer on 2026-12-29")})
        self.accept()
        self.check(0, "static")

    def test_wrong_file(self):
        self.write(SPECS + "other-decisions.md", block())
        os.remove(self.path(SPECS + "ADR-003.md"))
        self.check(1, "static", has=("belongs into ADR-003.md",))

    def test_duplicate_identifier(self):
        self.accept()
        self.write(SPECS + "ADR-003.md", block() + "\n" + block())
        self.check(1, "static", has=("BS-003-001: the identifier is used twice",))

    def test_removed_specification(self):
        self.specs({"BS-003-001": block(), "BS-003-002": block("BS-003-002")})
        self.accept()
        self.specs({"BS-003-001": block()})
        self.check(1, "static", has=("REMOVED BS-003-002",))

    def states(self, **changes):
        self.specs({"BS-003-001": block(**changes)})

    def test_lowered_state_and_coverage_and_a_raised_state_not_accepted(self):
        weak = dict(state="Non-compliant", coverage="Incomplete", open_work="correction planned")
        self.accept()
        self.states(state="Partially compliant", open_work="correction planned")
        self.check(1, "static", has=("LOWERED BS-003-001 state Compliant -> Partially compliant",))
        self.states(coverage="Incomplete", open_work="test planned")
        self.check(1, "static", has=("LOWERED BS-003-001 coverage Adequate -> Incomplete",))
        self.states(**weak)
        self.accept()
        self.states()
        self.check(1, "static", has=("RAISED BS-003-001 state Non-compliant -> Compliant",
                                     "RAISED BS-003-001 coverage Incomplete -> Adequate"))

    def test_missing_destination(self):
        for state in sb.NEEDS_DESTINATION:
            for open_work in ("none", "test planned", "test required first", "test planned; test required first"):
                for coverage in ("Adequate", "Incomplete"):
                    with self.subTest((state, open_work, coverage)):
                        self.states(state=state, coverage=coverage, open_work=open_work)
                        self.check(1, "static", has=("NO DESTINATION BS-003-001: state " + state,))
            for open_work in sb.DESTINATIONS:
                with self.subTest((state, open_work)):
                    self.states(state=state, coverage="Incomplete", open_work=open_work)
                    self.accept()
                    self.check(0, "static")

    def test_coverage_without_destination(self):
        self.states(coverage="Incomplete")
        self.check(1, "static", has=("NO DESTINATION BS-003-001: coverage Incomplete",))

    def test_destination_on_a_compliant_specification(self):
        for state in ("Compliant", "Not applicable"):
            self.states(state=state, open_work="verification planned")
            self.check(1, "static", has=("cannot have `correction planned`",))

    def test_unknown_term(self):
        for term in ("Coverage only", "correction planned, later"):
            self.states(state="Not verified", open_work=term)
            self.check(1, "static", has=("unknown term in Open work",))

    def test_gaps(self):
        for coverage in ("Adequate", "Incomplete"):
            with self.subTest(coverage):
                self.states(coverage=coverage, open_work="test planned", scenarios="Gap: no case with `a`, b")
                self.check(1, "static", has=("coverage %s needs a scenario" % coverage,))
        for coverage in ("Missing", "Ineffective", "Manual review required"):
            with self.subTest(coverage):
                self.states(coverage=coverage, open_work="test planned", scenarios="Gap: no case with `a`, b")
                self.accept()
                self.check(0, "static")
        self.states(coverage="Incomplete", open_work="test planned",
                    scenarios="`AlphaTest#keeps`, Review, Gap: RC-01, Gap: the second half")
        self.accept()
        self.check(0, "static")
        self.assertIn("\t2\t2\tAlphaTest#keeps Review\n", self.read(SPECS + "baseline.tsv"))
        self.states(coverage="Adequate", scenarios="Review")
        self.accept()
        self.check(0, "static")

    def test_scenario_taken_from_a_specification(self):
        self.states(scenarios="`AlphaTest#keeps`, `AlphaTest#refuses`")
        self.accept()
        self.states(scenarios="`AlphaTest#keeps`, Gap: the refusal")
        self.check(1, "static", has=("SCENARIO LOST AlphaTest#refuses (BS-003-001)", "GAPS BS-003-001 0 -> 1"))

    def test_scenarios_exchanged_with_the_same_number(self):
        self.states(scenarios="`AlphaTest#keeps`")
        self.accept()
        self.states(scenarios="`AlphaTest#refuses`")
        self.check(1, "static", has=("SCENARIO LOST AlphaTest#keeps (BS-003-001)",))

    def test_moved_out_of_a_flavour(self):
        self.accept()
        os.makedirs(os.path.dirname(self.path(SOURCE % ("testFull", "x"))))
        os.rename(self.path(SOURCE % ("test", "AlphaTest.kt")), self.path(SOURCE % ("testFull", "AlphaTest.kt")))
        self.check(1, "static", has=("SOURCE SET AlphaTest test -> testFull",))

    def test_invariant_without_specification_or_gap(self):
        self.accept()
        self.write("docs/architecture/decisions/ADR-003-x.md", "| **003-1** | A |\n| **003-2** | B |\n")
        self.check(1, "static", has=("invariant 003-2: no specification and no gap",))
        self.write("docs/testing/REGRESSION_COVERAGE.md", "| **RC-02** | Text about 003-1 | 003-2, 003-3 |\n")
        self.check(0, "static")

    def test_a_marker_that_appears_changes_or_goes(self):
        self.accept()
        self.check(0, "static")
        for annotation, difference in (
                ('KnownDeviation("BS-003-001", "not listed")', "MARKED AlphaTest#refuses KNOWN DEVIATION"),
                ('KnownDeviation("BS-003-001", ".")', "MARKER CHANGED AlphaTest#refuses KNOWN DEVIATION"),
                (None, "UNMARKED AlphaTest#refuses KNOWN DEVIATION"),
                ('Observation("BS-003-001", "a value")', "MARKED AlphaTest#refuses OBSERVATION")):
            with self.subTest(difference):
                self.mark(annotation)
                self.check(1, "static", has=("differs from the accepted baseline: " + difference,))
                self.accept(has=(difference,))
                self.check(0, "static")
        # Another layout of the same arguments is no change.
        self.mark('Observation(\n        "BS-003-001",\n        "a value",\n    )')
        self.check(0, "static", lacks=("MARKER",))

    def test_a_marker_of_a_base_class(self):
        self.write(SOURCE % ("test", "Bases.kt"), "package com.gesaracino.cithara\nabstract class Base {\n"
                                                  "    @Test fun inherited() {}\n}\nclass ChildTest : Base()\n")
        self.specs({"BS-003-001": block(scenarios="`ChildTest`")})
        self.accept()
        self.change(SOURCE % ("test", "Bases.kt"), "@Test fun", '@KnownDeviation("BS-003-001", "x") @Test fun')
        self.check(1, "static", has=("MARKED ChildTest#inherited KNOWN DEVIATION",))

    def test_arguments_of_a_marker_must_be_written_out(self):
        for arguments in ('"BS-003-001", ANY', '"BS-003-001", Regex.escape("x")'):
            self.mark("KnownDeviation(%s)" % arguments)
            self.check(1, "static", has=("AlphaTest#refuses: write the arguments of its marker out as text",))

    def test_text_outside_the_blocks(self):
        self.accept()
        self.change(SPECS + "ADR-003.md", "Some words.\n", "Some\nwords.\n")
        self.check(0, "static")
        for old, new in (("Some\nwords.", "Other words."),
                         ("# Specifications", "# Specifications\n\nNot on a metered network."),
                         ("- the change is listed.\n", "- the change is listed.\n\n## Exceptions\n\nBS-003-001 "
                                                       "does not apply.\n")):
            with self.subTest(new):
                before = self.read(SPECS + "ADR-003.md")
                self.change(SPECS + "ADR-003.md", old, new)
                self.check(1, "static", has=("REWORDED ADR-003.md",), lacks=("REWORDED BS",))
                self.write(SPECS + "ADR-003.md", before)

    def test_sentence_after_state_and_coverage(self):
        self.accept()
        self.check(0, "static")
        for changes in (dict(state="Compliant. Not on a metered network."), dict(coverage="Adequate. One case.")):
            self.states(**changes)
            self.check(1, "static", has=("REWORDED BS-003-001",))

    def test_emptied_tables(self):
        self.accept()
        for name, difference in (("scenarios.tsv", "SCENARIO ADDED AlphaTest"), ("baseline.tsv", "ADDED BS-003-001")):
            self.write(SPECS + name, self.read(SPECS + name).split("\n")[0] + "\n")
            self.check(1, "static", has=(difference,))

    def test_broken_table(self):
        self.accept()
        self.write(SPECS + "baseline.tsv", "something else\n")
        self.check(1, "static", has=("not a table with the columns",))


class ResultsTest(Tree):
    def setUp(self):
        super().setUp()
        self.results(self.PASSING)
        self.accept("--results", self.results_dir)

    def results_are(self, code, *cases, **expected):
        self.results(cases or self.PASSING)
        return self.check(code, "results", **expected)

    def deviating(self, state="Non-compliant", identifier="BS-003-001"):
        self.specs({"BS-003-001": block(state=state, coverage="Adequate",
                                        open_work="correction planned" if state != "Compliant" else "none")})
        self.mark()
        self.accept()
        return (("AlphaTest", "keeps", "passed"),
                ("AlphaTest", "refuses", "KNOWN DEVIATION %s: it is not listed" % identifier))

    def test_passing_control(self):
        self.results_are(0, has=("| Passed (test cases, counted per flavour) | 6 |", "| Blocking problems | 0 |",
                                 "does not prove the entry behind them"))
        self.assertIn("full=2 libre=2 play=2", self.read(SPECS + "scenarios.tsv"))

    def test_step_summary(self):
        target = os.path.join(self.temp.name, "summary.md")
        os.environ["GITHUB_STEP_SUMMARY"] = target
        self.results_are(0)
        with open(target, encoding="utf-8") as handle:
            self.assertIn("## Behavioural baseline: test results", handle.read())

    def test_skipped_at_run_time(self):
        for state in ("ignored", "got: <false>, expected: is <true>", "KNOWN UPSTREAM DEFECT X: y"):
            self.results_are(1, ("AlphaTest", "keeps", state), self.PASSING[1], has=("SKIPPED AlphaTest#keeps",))

    def test_switched_off_with_ignore(self):
        self.change(SOURCE % ("test", "AlphaTest.kt"), "@Test\n    fun keeps()", "@Ignore\n    @Test\n    fun keeps()")
        self.results_are(1, ("AlphaTest", "keeps", "ignored"), self.PASSING[1], has=("SKIPPED AlphaTest#keeps",))

    def test_failed_and_error(self):
        for state in ("failed", "error"):
            self.results_are(1, ("AlphaTest", "keeps", state), self.PASSING[1], has=("FAILED AlphaTest#keeps",))

    def test_deleted_method(self):
        self.change(SOURCE % ("test", "AlphaTest.kt"), "@Test\n    fun keeps()", "fun unused()")
        self.results_are(1, self.PASSING[1], has=("MISSING AlphaTest#keeps",))

    def test_class_missing_as_after_a_filter(self):
        self.results_are(1, ("OtherTest", "x", "passed"), has=("MISSING AlphaTest#keeps", "MISSING AlphaTest#refuses"))

    def test_fewer_parameterized_cases(self):
        def rows(count):
            return [("AlphaTest", "%s[%d]" % (m, i), "passed") for m in ("keeps", "refuses") for i in range(count)]
        self.results(rows(3))
        self.accept("--results", self.results_dir)
        self.results_are(0, *rows(3))
        self.results_are(1, *rows(2), has=("FEWER CASES AlphaTest (full, libre, play): 6 recorded, 4 ran",))
        # The cases of a new method do not make up for the lost ones.
        self.change(SOURCE % ("test", "AlphaTest.kt"), "    fun helper()", "    @Test fun more() {}\n    fun helper()")
        self.results_are(1, *rows(2) + [("AlphaTest", "more[%d]" % i, "passed") for i in range(3)],
                         has=("FEWER CASES AlphaTest", "new, not in scenarios.tsv yet: AlphaTest#more"))

    def test_one_flavour_missing(self):
        self.results(self.PASSING, flavours=("full", "libre"))
        self.check(1, "results", has=("NO RESULTS flavour play",))
        self.check(0, "results", "--flavours", "full,libre")
        self.results([("AlphaTest", "keeps", "passed")], flavours=("play",))
        self.check(1, "results", "--flavours", "play", has=("MISSING AlphaTest#refuses (play)",))

    def test_a_test_of_one_flavour(self):
        os.makedirs(os.path.dirname(self.path(SOURCE % ("testFull", "x"))))
        self.write(SOURCE % ("testFull", "CastTest.kt"), "package com.gesaracino.cithara\n"
                                                         "class CastTest { @Test fun casts() {} }\n")
        self.specs({"BS-003-001": block(scenarios="`CastTest`")})
        self.accept()
        self.results([("CastTest", "casts", "passed")], flavours=("full",))
        for flavour in ("libre", "play"):
            os.makedirs(self.path("app/build/test-results/test%sDebugUnitTest" % flavour.capitalize()))
        self.check(0, "results", has=("| Passed (test cases, counted per flavour) | 1 |",))

    def test_known_deviation_is_not_a_pass(self):
        self.results_are(0, *self.deviating(), has=(
            "| Passed (test cases, counted per flavour) | 3 |",
            "| Known deviations (expected failures, not passes) | 1 |",
            "BS-003-001 AlphaTest#refuses (full, libre, play): KNOWN DEVIATION BS-003-001: it is not listed"))

    def test_known_deviation_on_a_compliant_specification(self):
        self.results_are(1, *self.deviating(state="Compliant"), has=("WRONG DEVIATION AlphaTest#refuses",))

    def test_known_deviation_of_another_specification(self):
        self.results_are(1, *self.deviating(identifier="BS-003-099"),
                         has=("BS-003-099 does not name this test",))

    def test_known_deviation_of_a_test_no_specification_names(self):
        self.results_are(1, *self.PASSING + (("OtherTest", "x", "KNOWN DEVIATION BS-003-001: y"),),
                         has=("WRONG DEVIATION OtherTest#x",))

    def marked(self, code, words, state="Compliant", test="AlphaTest", **expected):
        self.specs({"BS-003-001": block(state=state,
                                        open_work="verification planned" if state in sb.NEEDS_DESTINATION else "none")})
        if words.startswith("OBSERVATION"):
            self.mark('Observation("BS-003-001", "a value")')
        self.accept()
        cases = list(self.PASSING) if test != "AlphaTest" else [self.PASSING[0]]
        self.results_are(code, *cases + [(test, "refuses", words + ": a value")], **expected)

    def test_marker_that_the_tables_do_not_hold(self):
        for state, annotation, words in (
                ("Non-compliant", 'KnownDeviation("BS-003-001", ".")', "KNOWN DEVIATION"),
                ("Not verified", 'Observation("BS-003-001", "x")', "OBSERVATION")):
            self.mark(None)
            self.specs({"BS-003-001": block(state=state, open_work="verification planned")})
            self.accept()
            marked = (self.PASSING[0], ("AlphaTest", "refuses", words + " BS-003-001: x"))
            self.mark(annotation)
            self.results_are(1, *marked, has=("scenarios.tsv does not hold this test as marked",))
            self.accept()
            self.results_are(0, *marked)

    def test_observation_is_listed_and_is_no_pass(self):
        self.marked(0, "OBSERVATION BS-003-001", state="Not verified", has=(
            "| Passed (test cases, counted per flavour) | 3 |",
            "| Observations without an assertion (not passes) | 1 |"))

    def test_observation_where_none_is_allowed(self):
        for state in ("Compliant", "Not applicable"):
            self.marked(1, "OBSERVATION BS-003-001", state=state, has=(
                "WRONG OBSERVATION AlphaTest#refuses", "BS-003-001 is %s, which allows no observation" % state))
        for words, test in (("OBSERVATION BS-003-099", "AlphaTest"), ("OBSERVATION BS-003-001", "OtherTest")):
            self.marked(1, words, state="Not verified", test=test, has=("does not name this test",))

    def test_pending_revalidation_is_listed_and_is_no_pass(self):
        self.marked(0, "REVALIDATION PENDING BS-003-001", state="Not applicable", has=(
            "| Passed (test cases, counted per flavour) | 3 |", "| Revalidations pending (not passes) | 1 |"))

    def test_pending_revalidation_of_a_test_its_specification_does_not_name(self):
        for words, test in (("REVALIDATION PENDING BS-003-099", "AlphaTest"),
                            ("REVALIDATION PENDING BS-003-001", "OtherTest")):
            self.marked(1, words, test=test, has=("WRONG REVALIDATION PENDING %s#refuses" % test,
                                                  "does not name this test"))

    def test_named_gaps_are_counted(self):
        self.specs({"BS-003-001": block(coverage="Incomplete", open_work="test planned",
                                        scenarios="`AlphaTest`, Gap: RC-01")})
        self.accept()
        self.results_are(0, has=("| Named gaps (no scenario) | 1 |", "BS-003-001: RC-01"))

    def test_broken_specification(self):
        self.specs({"BS-003-001": block(state="Not verified")})
        self.results_are(1, has=("BASELINE: NO DESTINATION",))

    def test_server_scenarios(self):
        self.write(SOURCE % ("test", "servertest/common/LiveSuite.kt"),
                   "package com.gesaracino.cithara.servertest.common\nclass LiveSuite {\n"
                   "    @Test fun reads() {}\n    @Test fun writes() {}\n}\n")
        lists = "tools/api-compat/expected-results/a.tsv"
        header = "test\texclusive\tshared\n"
        self.write(lists, header + "common.LiveSuite.reads\tpass\t-\ncommon.LiveSuite.writes\tskip:x\tpass\n")
        self.specs({"BS-003-001": block(scenarios="`LiveSuite`")})
        self.accept()
        self.assertIn("LiveSuite\tservertest\tservers=2\t", self.read(SPECS + "scenarios.tsv"))
        self.results_are(0, has=("Server scenarios, not run here", "- LiveSuite"))
        self.write(lists, header + "common.LiveSuite.reads\tpass\t-\ncommon.LiveSuite.writes\tskip:x\tskip:x\n")
        self.results_are(1, has=("FEWER CASES LiveSuite: 2 cases passed on a server, 1 now",))
        self.write(lists, header + "common.LiveSuite.reads\tpass\t-\n")
        self.results_are(1, has=("MISSING LiveSuite#writes: no such method, or in no list",))
        self.specs({"BS-003-001": block(scenarios="`LiveSuite#writes`")})
        self.write(lists, header + "common.LiveSuite.writes\topen:F-1:x\t-\n")
        self.results_are(1, has=("NEVER PASSES LiveSuite#writes",))

    def test_device_scenarios(self):
        self.write(SOURCE % ("androidTest", "DeviceTest.kt"), "package com.gesaracino.cithara\n"
                                                             "class DeviceTest { @Test fun plays() {} }\n")
        self.specs({"BS-003-001": block(scenarios="`DeviceTest#plays`")})
        self.accept()
        self.results_are(0, has=("Device scenarios, not run here", "- DeviceTest",
                                 "| Passed (test cases, counted per flavour) | 0 |"))

    def test_bad_usage(self):
        self.check(2, "results", "--flavours", "other")
        self.check(2, "no-such-command")
        self.check(2)
        self.check(2, "accept", "--results", os.path.join(self.temp.name, "nowhere"))


class WorkflowTest(unittest.TestCase):
    def test_ci_has_a_job_for_every_flavour(self):
        """Each job judges its own flavour only, so a flavour that leaves the matrix would go unnoticed."""
        with open(os.path.join(sb.ROOT, ".github/workflows/ci.yml"), encoding="utf-8") as handle:
            workflow = handle.read()
        self.assertEqual(sorted(sb.FLAVOURS), sorted(re.findall(r"^ +- flavour: (\S+)$", workflow, re.M)))


class AcceptTest(Tree):
    def test_names_every_lowering(self):
        def rows(count):
            return [("AlphaTest", "%s[%d]" % (m, i), "passed") for m in ("keeps", "refuses") for i in range(count)]
        first = {
            "BS-003-001": block(scenarios="`AlphaTest#keeps`, `AlphaTest#refuses`"),
            "BS-003-002": block("BS-003-002", coverage="Incomplete", open_work="test required first"),
            "BS-003-003": block("BS-003-003"),
        }
        self.specs(first)
        self.results(rows(2))
        self.accept("--results", self.results_dir, has=("ADDED BS-003-003",))
        self.specs({
            "BS-003-001": block(state="Not verified", coverage="Incomplete", open_work="verification planned",
                                scenarios="`AlphaTest#keeps`", then="- something."),
            "BS-003-002": block("BS-003-002", coverage="Incomplete", open_work="test planned"),
        })
        self.results(rows(1))
        self.accept("--results", self.results_dir, has=(
            "REWORDED BS-003-001",
            "LOWERED BS-003-001 state Compliant -> Not verified",
            "LOWERED BS-003-001 coverage Adequate -> Incomplete",
            "SCENARIO LOST AlphaTest#refuses (BS-003-001)",
            "REQUIREMENT DROPPED BS-003-002",
            "REMOVED BS-003-003",
            "FEWER CASES AlphaTest full 4 -> 2",
        ))
        self.check(0, "static")

    def test_raised_and_added(self):
        self.specs({"BS-003-001": block(state="Non-compliant", coverage="Missing", open_work="correction planned",
                                        scenarios="Gap: all")})
        self.accept()
        self.specs({"BS-003-001": block()})
        self.accept(has=("RAISED BS-003-001 state Non-compliant -> Compliant",
                         "RAISED BS-003-001 coverage Missing -> Adequate", "SCENARIO ADDED AlphaTest (BS-003-001)",
                         "SCENARIO ADDED AlphaTest (class, 2 methods)"))
        self.change(SOURCE % ("test", "AlphaTest.kt"), "    fun helper()", "    @Test fun more() {}\n    fun helper()")
        self.accept(has=("SCENARIO ADDED AlphaTest#more", "1 difference(s)"))

    def test_without_results_the_numbers_stay(self):
        self.accept(has=("NO CASE NUMBER AlphaTest full",))
        self.results(self.PASSING)
        self.accept("--results", self.results_dir, lacks=("NO CASE NUMBER",))
        self.accept(lacks=("NO CASE NUMBER",))
        self.assertIn("full=2 libre=2 play=2", self.read(SPECS + "scenarios.tsv"))
        self.results(self.PASSING, flavours=("play",))
        self.accept("--results", self.results_dir, has=("NO CASE NUMBER AlphaTest full, the recorded number stays",))
        self.assertIn("full=2 libre=2 play=2", self.read(SPECS + "scenarios.tsv"))

    def test_writes_nothing_on_a_broken_block(self):
        self.accept()
        before = self.read(SPECS + "baseline.tsv")
        self.specs({"BS-003-001": block(state="Not verified")})
        self.write(SPECS + "baseline.tsv", before)
        self.check(1, "accept", has=("Nothing was written",))
        self.assertEqual(before, self.read(SPECS + "baseline.tsv"))


class ClosureTest(Tree):
    def required(self, coverage="Adequate", scenarios="`AlphaTest`", state="Compliant"):
        destination = "correction planned; " if state != "Compliant" else ""
        self.specs({"BS-003-001": block(coverage=coverage, scenarios=scenarios, state=state,
                                        open_work=destination + "test required first")})
        self.accept()

    def test_settled(self):
        self.required()
        self.results(self.PASSING)
        self.check(0, "closure", has=("1 specification(s) need a test first, 0 open",))

    def test_a_known_deviation_settles(self):
        self.mark()
        self.required(state="Non-compliant")
        self.results([self.PASSING[0], ("AlphaTest", "refuses", "KNOWN DEVIATION BS-003-001: x")])
        self.check(0, "closure")

    def test_a_gap_never_settles(self):
        self.required(scenarios="`AlphaTest`, Gap: the other half")
        self.results(self.PASSING)
        self.check(1, "closure", has=("OPEN BS-003-001: gap: the other half", "1 open"))
        self.required(coverage="Missing", scenarios="Gap: all")
        self.check(1, "closure", has=("coverage Missing", "no test"))

    def test_observation_pending_and_missing_results_never_settle(self):
        self.required()
        for words, reason in (("OBSERVATION", "observation"), ("REVALIDATION PENDING", "revalidation pending")):
            self.results([self.PASSING[0], ("AlphaTest", "refuses", words + " BS-003-001: x")])
            self.check(1, "closure", has=("AlphaTest: " + reason,))
        self.results([self.PASSING[0]])
        self.check(1, "closure", has=("AlphaTest: did not run",))
        shutil.rmtree(self.results_dir)
        self.check(1, "closure", has=("AlphaTest: no input (full, libre, play)",))

    def test_the_input_that_was_read_is_printed(self):
        self.required()
        self.results(self.PASSING, flavours=("full", "libre"))
        self.check(1, "closure", has=("full: 1 result file(s), 1 of 1 named class(es) with a result",
                                      "play: no folder testPlayDebugUnitTest", "Real servers: no run read"))

    def test_another_results_folder(self):
        self.required()
        self.results(self.PASSING)
        other = os.path.join(self.temp.name, "elsewhere")
        shutil.move(self.results_dir, other)
        self.check(1, "closure", has=("AlphaTest: no input",))
        self.check(0, "closure", "--results", other, has=("0 open",))

    def test_a_removed_result_opens_it_again_with_the_reason(self):
        self.required()
        self.results(self.PASSING)
        self.check(0, "closure", has=("0 open",))
        os.remove(self.path("app/build/test-results/testLibreDebugUnitTest/TEST-AlphaTest.xml"))
        self.check(1, "closure", has=("OPEN BS-003-001: AlphaTest: no input (libre)",))
        self.results(self.PASSING, flavours=("full", "play"))
        self.check(1, "closure", has=("AlphaTest: no input (libre)",))
        self.check(0, "closure", "--flavours", "full,play")
        self.results([self.PASSING[0]])
        self.check(1, "closure", has=("AlphaTest: did not run (full, libre, play; refuses)",), lacks=("no input",))
        for state in ("failed", "ignored"):
            self.results([self.PASSING[0], ("AlphaTest", "refuses", state)])
            word = "failed" if state == "failed" else "skipped"
            self.check(1, "closure", has=("AlphaTest: %s (full, libre, play; refuses)" % word,))

    def test_fewer_parameterized_cases(self):
        rows = [("AlphaTest", "%s[%d]" % (m, i), "passed") for m in ("keeps", "refuses") for i in range(2)]
        self.required()
        self.results(rows)
        self.accept("--results", self.results_dir)
        self.check(0, "closure")
        self.results(rows[:-1])
        self.check(1, "closure", has=("AlphaTest: did not run (full, libre, play)",))

    def test_a_deviation_has_its_own_line_and_an_unrecorded_one_does_not_settle(self):
        self.mark()
        self.required(state="Non-compliant")
        marked = [self.PASSING[0], ("AlphaTest", "refuses", "KNOWN DEVIATION BS-003-001: x")]
        self.results(marked)
        self.check(0, "closure", has=("KNOWN DEVIATION BS-003-001: AlphaTest#refuses (full, libre, play), not a pass",))
        self.mark(None)
        self.accept()
        self.check(1, "closure", has=("AlphaTest: wrong marker (full, libre, play; refuses)",))

    def test_a_device_scenario_has_no_input(self):
        self.write(SOURCE % ("androidTest", "DeviceTest.kt"), "package com.gesaracino.cithara\n"
                                                             "class DeviceTest { @Test fun plays() {} }\n")
        self.required(scenarios="`DeviceTest#plays`")
        self.results(self.PASSING)
        self.check(1, "closure", has=("DeviceTest: no input (device)",))


class ServerClosureTest(Tree):
    """Real runs as run-integration.sh leaves them: one folder for each server."""

    SUITE = "package com.gesaracino.cithara.servertest.common\nclass LiveSuite {\n    @Test fun reads() {}\n}\n"

    def setUp(self):
        super().setUp()
        self.write(SOURCE % ("test", "servertest/common/LiveSuite.kt"), self.SUITE)
        self.write("tools/api-compat/expected-results/a.tsv",
                   "test\texclusive\tshared\ncommon.LiveSuite.reads\tpass\t-\n")
        self.specs({"BS-003-001": block(scenarios="`LiveSuite#reads`", open_work="test required first")})
        self.accept()
        self.servers = os.path.join(self.temp.name, "runs")

    def run_of(self, server, state, category="", reason="", name="reads"):
        """One case in the run of one server: state is what the XML says."""
        inner = {"passed": "", "failed": '<failure message="boom"/>', "skipped": "<skipped/>"}[state]
        case = "common.LiveSuite"
        self.write(os.path.join(self.servers, server, "junit/TEST-a.xml"),
                   '<testsuite><testcase classname="%s.servertest.%s" name="%s">%s</testcase></testsuite>'
                   % (PKG, case, name, inner))
        self.write(os.path.join(self.servers, server, "skip-ledger.tsv"), "test\tserver\tcategory\treason\n"
                   + ("%s.%s\t%s\t%s\t%s\n" % (case, name, server, category, reason) if category else ""))

    def closure(self, code, *has):
        self.check(code, "closure", "--servers", self.servers, has=has)

    def test_the_expected_list_shows_no_execution(self):
        self.check(1, "closure", has=("OPEN BS-003-001: LiveSuite: no input",))

    def test_passed_on_one_server(self):
        self.run_of("ampache", "passed", "open finding", "expected failure (F-27): AssertionError: x")
        self.run_of("gonic", "passed")
        self.closure(0, "0 open", "ampache 1 case(s), gonic 1 case(s)")

    def test_open_on_every_server_although_the_xml_passes(self):
        self.run_of("ampache", "passed", "open finding", "expected failure (F-27): AssertionError: x")
        self.closure(1, "LiveSuite: open F-27 on ampache (reads)")
        self.run_of("gonic", "skipped", "unsupported")
        self.closure(1, "LiveSuite: open F-27 on ampache, skipped elsewhere: unsupported (reads)")

    def test_skipped_everywhere(self):
        self.run_of("ampache", "skipped", "needs configuration")
        self.closure(1, "LiveSuite: skipped everywhere: needs configuration (reads)")

    def test_a_failure_on_one_server_is_not_hidden_by_a_pass_on_another(self):
        self.run_of("ampache", "failed")
        self.run_of("gonic", "passed")
        self.closure(1, "LiveSuite: failed on ampache (reads)")

    def test_no_run_of_the_class_or_not_of_the_case(self):
        os.makedirs(self.servers)
        self.closure(1, "no run in it", "LiveSuite: no input")
        self.run_of("gonic", "passed", name="other")
        self.closure(1, "LiveSuite: did not run (reads)")

    def test_a_folder_that_does_not_exist(self):
        self.check(2, "closure", "--servers", self.servers, has=("no folder",))


class NotSettledTest(Tree):
    ID = "BS-004-013"

    def hidden(self, identifier=ID, **changes):
        fields = dict(state=sb.HIDDEN, coverage=sb.HIDDEN, open_work="remaining work planned")
        fields.update(changes)
        self.specs({identifier: block(identifier, **fields)})

    def test_the_neutral_status_passes_static_and_stays_open(self):
        self.hidden()
        self.accept()
        self.check(0, "static")
        self.results(self.PASSING)
        self.check(0, "results")
        self.check(1, "closure", has=(
            "OPEN BS-004-013: the status is not public; settled outside this check only",
            "0 specification(s) need a test first, 0 open; 1 more with a status that is not public"))
        self.hidden(open_work="test required first; remaining work planned", scenarios="`AlphaTest`, Gap: a part")
        self.accept()
        self.check(1, "closure", has=("settled outside this check only; gap: a part",
                                      "1 specification(s) need a test first, 1 open."), lacks=("coverage",))

    def test_only_the_listed_specifications(self):
        self.assertEqual(7, len(sb.HIDDEN_SPECS))
        self.hidden("BS-003-001")
        self.check(1, "static", has=("BS-003-001: `Not settled` and `remaining work planned` are only for",))

    def test_state_coverage_and_open_work_stand_together(self):
        for changes in (dict(state="Compliant"), dict(coverage="Adequate"), dict(open_work="none"),
                        dict(open_work="correction planned; remaining work planned"),
                        dict(open_work="verification planned; remaining work planned"),
                        dict(open_work="test planned; remaining work planned"),
                        dict(open_work="test required first"),
                        dict(state="Not settled. It fails."),
                        dict(state="Not verified", coverage="Missing")):
            with self.subTest(changes):
                self.hidden(**changes)
                self.check(1, "static", has=("BS-004-013: `Not settled` stands for State and Coverage together",))

    def test_no_marked_test_names_it(self):
        self.mark('KnownDeviation("BS-004-013", "told apart")')
        self.hidden(scenarios="`AlphaTest#keeps`")
        output = self.check(1, "static", has=("AlphaTest#refuses: its marker names BS-004-013",))
        self.assertNotIn("told apart", output)
        self.results([self.PASSING[0], ("AlphaTest", "refuses", "KNOWN DEVIATION BS-004-013: told apart")])
        self.check(1, "results", has=("BASELINE: AlphaTest#refuses: its marker names BS-004-013",
                                      "WRONG DEVIATION AlphaTest#refuses"), lacks=("told apart",))
        for words in ("OBSERVATION", "REVALIDATION PENDING"):
            self.results([("OtherTest", "x", words + " BS-004-013: told apart")])
            self.check(1, "results", has=("BS-004-013 has a status that is not public",), lacks=("told apart",))

    def test_hiding_and_showing_are_differences_of_their_own(self):
        public = block(self.ID, state="Non-compliant", coverage="Missing", scenarios="Gap: all",
                       open_work="correction planned")
        self.specs({self.ID: public})
        self.accept()
        self.hidden(scenarios="Gap: all")
        lines = ("STATUS HIDDEN BS-004-013 state Non-compliant -> Not settled",
                 "STATUS HIDDEN BS-004-013 coverage Missing -> Not settled")
        self.check(1, "static", has=lines, lacks=("LOWERED", "RAISED"))
        self.accept(has=lines)
        self.specs({self.ID: public})
        self.check(1, "static", has=("STATUS SHOWN BS-004-013 state Not settled -> Non-compliant",
                                     "STATUS SHOWN BS-004-013 coverage Not settled -> Missing"))


class RecordTest(Tree):
    """The record of the HTTP client: read on every run, whatever Gradle reuses."""

    FIRST = "".join("reference.%s=%s\n" % item for item in sb.FIRST_REFERENCE.items()) + "recorded.on=2000-01-01\n"

    def record(self, **changes):
        """A pending entry; a change of None takes the field out."""
        today = datetime.date.today()
        fields = {name: "1.0" for name in sb.LIBRARIES}
        fields.update(reason="a security update", owner="an owner", approved="the maintainer, today",
                      since=str(today), until=str(today + datetime.timedelta(days=10)))
        fields.update(changes)
        self.write(sb.RECORD, "# pending\n" + self.FIRST + "".join(
            "pending.%s=%s\n" % item for item in fields.items() if item[1] is not None))

    def problems(self, today="2026-03-05", **changes):
        self.record(**dict(dict(since="2026-03-01", until="2026-03-10"), **changes))
        return sb.read_record(self.root, datetime.date.fromisoformat(today))[1:]

    def test_the_last_day_and_the_day_after(self):
        problems, pending = self.problems(today="2026-03-10")
        self.assertEqual([], problems)
        self.assertIn("revalidation pending (not a pass, no authorization to release): owner an owner, until "
                      "2026-03-10", pending)
        problems, pending = self.problems(today="2026-03-11")
        self.assertEqual("", pending)
        self.assertIn("overdue: owner an owner, until 2026-03-10", problems[0])

    def test_thirty_days_and_not_thirty_one(self):
        self.assertEqual([], self.problems(until="2026-03-31")[0])
        self.assertIn("more than 30 days", self.problems(until="2026-04-01")[0][0])

    def test_an_incomplete_entry(self):
        for field in sb.LIBRARIES + ("reason", "owner", "approved", "since", "until"):
            for value in (None, "  "):
                with self.subTest((field, value)):
                    problems, pending = self.problems(**{field: value})
                    self.assertIn("pending.%s is missing" % field, problems[0])
                    self.assertEqual("", pending)
        self.assertIn("is not an ISO date", self.problems(until="soon")[0][0])
        self.assertIn("is not an ISO date", self.problems(since="20260301")[0][0])
        self.assertIn("in the future", self.problems(since="2026-03-06")[0][0])

    def test_a_line_java_would_read_otherwise(self):
        for line in ("pending.until: 2999-01-01", "pending.owner=a \\", "recorded.on=2000-01-02"):
            with self.subTest(line):
                self.write(sb.RECORD, self.FIRST + line + "\n")
                self.assertIn("cannot read the line", sb.read_record(self.root, datetime.date.today())[1][0])

    def test_the_first_record_is_no_validation(self):
        self.write(sb.RECORD, self.FIRST)
        self.accept(has=("ADDED http-client-validation.properties",))
        output = self.check(0, "static", has=("no change since the first record; not revalidated",))
        self.assertNotIn("validated", output.replace("revalidated", ""))
        self.results(self.PASSING)
        self.check(0, "results", has=("no change since the first record; not revalidated",))

    def test_a_pending_entry_is_printed_and_is_no_pass(self):
        self.specs({"BS-008-005": block("BS-008-005", open_work="test required first")})
        self.record()
        self.accept()
        self.check(0, "static", has=("BS-008-005: revalidation pending", "owner an owner, until "),
                   lacks=("not revalidated",))
        self.results(self.PASSING)
        self.check(0, "results", has=("| Revalidations pending (not passes) | 1 |",
                                      "HTTP client record: BS-008-005: revalidation pending"))
        self.check(1, "closure", has=("OPEN BS-008-005: revalidation pending",
                                      "owner an owner, until "))

    def test_an_overdue_entry_blocks_every_command_although_the_results_pass(self):
        self.record(since="2000-01-01", until="2000-01-31")
        self.results(self.PASSING)
        self.check(1, "accept", has=("Nothing was written", "overdue"))
        self.write(sb.RECORD, self.FIRST)
        self.accept()
        self.record(since="2000-01-01", until="2000-01-31")
        for command in ("static", "results", "closure"):
            with self.subTest(command):
                self.check(1, command, has=("the revalidation is overdue: owner an owner, until 2000-01-31",))

    def test_every_change_of_the_record_is_a_difference(self):
        difference = ("REWORDED http-client-validation.properties",)
        self.record()
        self.accept()
        self.check(0, "static")
        self.write(sb.RECORD, "# another comment\n\n" + self.read(sb.RECORD))
        self.check(0, "static")
        self.record(until=str(datetime.date.today() + datetime.timedelta(days=11)))
        self.check(1, "static", has=difference)
        self.accept(has=difference)
        os.remove(self.path(sb.RECORD))
        self.check(1, "static", has=("REMOVED http-client-validation.properties",))


@unittest.skipUnless(shutil.which("git"), "git is needed")
class ReportTest(Tree):
    def git(self, *arguments):
        environment = dict(os.environ, GIT_CONFIG_GLOBAL=os.devnull, GIT_CONFIG_NOSYSTEM="1")
        subprocess.run(["git", "-C", self.root, "-c", "user.name=t", "-c", "user.email=t@example.invalid",
                        "-c", "commit.gpgsign=false"] + list(arguments), check=True, env=environment,
                       stdout=subprocess.PIPE, stderr=subprocess.PIPE)

    def test_report(self):
        self.write(".github/workflows/ci.yml", "steps\n")
        self.write("app/build.gradle", "android\n")
        self.accept()
        self.git("init", "-q")
        self.git("add", ".")
        self.git("commit", "-q", "-m", "start")
        self.check(0, "report", "HEAD", has=("  no change", "Changed test files with a named scenario "
                                             "(assertions before -> after)\n  none",
                                             "Changed files of the protection itself\n  none"))
        self.specs({"BS-003-001": block(coverage="Incomplete", open_work="test planned", then="- less."),
                    "BS-003-002": block("BS-003-002")})
        self.accept()
        self.change(SOURCE % ("test", "AlphaTest.kt"), "assertEquals(1, 1)", "")
        self.write(".github/workflows/ci.yml", "no steps\n")
        self.write("app/src/test/resources/fixtures/one.json", "{}")
        self.write("app/src/test/java/Unrelated.kt", "class Unrelated\n")
        self.check(0, "report", "HEAD", has=(
            "REWORDED BS-003-001", "LOWERED BS-003-001 coverage Adequate -> Incomplete", "ADDED BS-003-002",
            "M app/src/test/java/com/gesaracino/cithara/AlphaTest.kt: 2 -> 1", "M .github/workflows/ci.yml",
            "M docs/testing/specifications/baseline.tsv", "A app/src/test/resources/fixtures/one.json"),
            lacks=("Unrelated", "  M app/build.gradle"))
        os.remove(self.path(SOURCE % ("test", "AlphaTest.kt")))
        self.check(0, "report", "HEAD", has=("D app/src/test/java/com/gesaracino/cithara/AlphaTest.kt: 2 -> deleted",))

    def test_unknown_commit_is_bad_usage(self):
        self.git("init", "-q")
        self.check(2, "report", "nothing")


if __name__ == "__main__":
    unittest.main()
