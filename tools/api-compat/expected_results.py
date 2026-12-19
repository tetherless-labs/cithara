#!/usr/bin/env python3
"""Expected-results list of the real-server integration runs.

The integration suites have many legitimate skips (unsupported, not applicable,
capability not declared, needs configuration, open finding), so a skip cannot
fail a run by itself. Instead every server has a reviewed list,
expected-results/<label>.tsv, with the expected outcome of every case in each
mode (exclusive, shared). run-integration.sh runs `check` after the Gradle run:

  expected_results.py check <results-dir> <label> <exclusive|shared>
  expected_results.py write <results-dir> <label> <exclusive|shared>

<results-dir> is a results folder of run-integration.sh (junit/*.xml and
skip-ledger.tsv); <label> is its name (navidrome, gonic, lms, ampache,
nextcloud, ampache-transcode, ...). Python 3, standard library only.

Outcomes (the cells of the list):
  pass                    the case ran and passed
  skip:<category>         the case was skipped with that ledger category
  open:<F-xx>:<signature> an @OpenFinding case that failed as expected; the
                          signature is the start of "<Exception>: <first line>"
                          that SkipLedger recorded (an empty signature matches any)
                          `write` keeps such a cell, trimmed by hand, while it still
                          matches the run (same finding, signature starts with it)
  -                       this mode has not been recorded yet (a case of the run with "-" is judged like an unlisted one)

Exit status: 0 nothing wrong, 1 a problem, 2 usage error or no list for the label.
Only case names, categories and (already scrubbed) open-finding signatures are
printed, never the reason of a skip.
"""

import argparse
import os
import re
import sys
import xml.etree.ElementTree as ET

MODES = ("exclusive", "shared")
HEADER = ("test", "exclusive", "shared")
PACKAGE_PREFIX = "com.gesaracino.cithara.servertest."
LISTS_DIR = os.path.join(os.path.dirname(os.path.abspath(__file__)), "expected-results")
OPEN_FINDING = "open finding"
EXPECTED_RE = re.compile(r"^expected failure \(([^)]+)\)(?:: (.*))?$")
FIXED_RE = re.compile(r"^finding fixed\b.*\(([^)]+)\)\s*$")
LABEL_RE = re.compile(r"^[A-Za-z0-9][A-Za-z0-9._-]*$")
LIMIT = 160


class UsageError(Exception):
    pass


def clip(text):
    text = " ".join(text.split())
    return text if len(text) <= LIMIT else text[:LIMIT] + "..."


def read_ledger(results_dir):
    """test -> (category, reason) from skip-ledger.tsv; {} when the file is absent."""
    path = os.path.join(results_dir, "skip-ledger.tsv")
    ledger = {}
    if not os.path.isfile(path):
        return ledger
    with open(path, encoding="utf-8") as handle:
        for number, line in enumerate(handle):
            line = line.rstrip("\n")
            if number == 0 and line.startswith("test\t"):
                continue
            parts = line.split("\t", 3)
            if len(parts) >= 3 and parts[0]:
                ledger[parts[0]] = (parts[2], parts[3] if len(parts) > 3 else "")
    return ledger


def case_name(classname):
    return classname[len(PACKAGE_PREFIX):] if classname.startswith(PACKAGE_PREFIX) else classname


def read_junit(results_dir):
    """test -> 'pass' | 'skip' | 'fail' from junit/*.xml."""
    folder = os.path.join(results_dir, "junit")
    cases = {}
    if not os.path.isdir(folder):
        return cases
    rank = {"pass": 0, "skip": 1, "fail": 2}
    for name in sorted(os.listdir(folder)):
        if not name.endswith(".xml"):
            continue
        for case in ET.parse(os.path.join(folder, name)).getroot().iter("testcase"):
            key = case_name(case.get("classname", "")) + "." + case.get("name", "")
            if case.find("failure") is not None or case.find("error") is not None:
                state = "fail"
            elif case.find("skipped") is not None:
                state = "skip"
            else:
                state = "pass"
            if key not in cases or rank[state] > rank[cases[key]]:
                cases[key] = state
    return cases


def observed(results_dir):
    """test -> outcome string: pass, fail, fixed:<F>, skip:<category>, open:<F>:<signature>."""
    ledger = read_ledger(results_dir)
    outcomes = {}
    for test, state in read_junit(results_dir).items():
        category, reason = ledger.get(test, (None, ""))
        if state == "fail":
            outcomes[test] = "fail"
        elif state == "skip":
            outcomes[test] = "skip:" + (category or "unrecorded")
        elif category == OPEN_FINDING and EXPECTED_RE.match(reason):
            found = EXPECTED_RE.match(reason)
            outcomes[test] = "open:%s:%s" % (found.group(1), found.group(2) or "")
        elif category == OPEN_FINDING and FIXED_RE.match(reason):
            outcomes[test] = "fixed:" + FIXED_RE.match(reason).group(1)
        else:
            outcomes[test] = "pass"
    return outcomes


def list_path(label, lists_dir):
    if not LABEL_RE.match(label):
        raise UsageError("not a valid label: %r" % label)
    return os.path.join(lists_dir, label + ".tsv")


def read_list(path):
    """test -> {'exclusive': cell, 'shared': cell}."""
    rows = {}
    with open(path, encoding="utf-8") as handle:
        for number, line in enumerate(handle, 1):
            line = line.rstrip("\n")
            if not line.strip() or line.startswith("#"):
                continue
            parts = line.split("\t")
            if parts[0] == "test" and number == 1:
                continue
            if len(parts) != 3 or not parts[0]:
                raise UsageError("%s:%d: expected 3 tab-separated columns" % (path, number))
            rows[parts[0]] = {"exclusive": parts[1], "shared": parts[2]}
    return rows


def write_list(path, rows):
    os.makedirs(os.path.dirname(path), exist_ok=True)
    temp = path + ".tmp"
    with open(temp, "w", encoding="utf-8", newline="\n") as handle:
        handle.write("\t".join(HEADER) + "\n")
        for test in sorted(rows):
            handle.write("%s\t%s\t%s\n" % (test, rows[test]["exclusive"], rows[test]["shared"]))
    os.replace(temp, path)


def compare(test, expected, actual):
    """(level, message) for a listed case whose mode column is recorded, or None when it matches."""
    if actual == "fail":
        return ("FAIL", "%s: case failed" % test)
    if actual.startswith("fixed:"):
        return ("NOTE", "%s: finding fixed (%s): remove the annotation and update the list" % (test, actual[6:]))
    if expected == "pass":
        if actual == "pass":
            return None
        if actual.startswith("skip:"):
            return ("FAIL", "%s: unexpected skip (category: %s)" % (test, actual[5:]))
        if actual.startswith("open:"):
            return ("FAIL", "%s: unexpected open-finding failure (%s)" % (test, actual.split(":", 2)[1]))
    if expected.startswith("skip:"):
        if actual == "pass":
            return ("NOTE", "%s: now runs (was skip: %s): update the list" % (test, expected[5:]))
        if actual == expected:
            return None
        if actual.startswith("skip:"):
            return ("FAIL", "%s: skip category changed (expected %s, now %s)" % (test, expected[5:], actual[5:]))
        if actual.startswith("open:"):
            return ("FAIL", "%s: skip category changed (expected %s, now an open finding failure %s)"
                    % (test, expected[5:], actual.split(":", 2)[1]))
    if expected.startswith("open:"):
        _, finding, signature = (expected.split(":", 2) + ["", ""])[:3]
        if actual == "pass":
            return ("NOTE", "%s: open finding %s no longer fails: update the list" % (test, finding))
        if actual.startswith("skip:"):
            return ("FAIL", "%s: unexpected skip (category: %s; expected open finding %s)" % (test, actual[5:], finding))
        if actual.startswith("open:"):
            _, found, seen = (actual.split(":", 2) + ["", ""])[:3]
            if found == finding and seen.startswith(signature):
                return None
            return ("FAIL", "%s: open finding fails differently (expected %s: %s; now %s: %s)"
                    % (test, finding, clip(signature), found, clip(seen)))
    return ("FAIL", "%s: unrecognised expectation %r (now %s)" % (test, clip(expected), actual.split(":", 1)[0]))


def check(results_dir, label, mode, lists_dir):
    path = list_path(label, lists_dir)
    if not os.path.isfile(path):
        print("expected-results: no list for %s (%s)" % (label, path))
        return 2
    rows = read_list(path)
    actual = observed(results_dir)
    if not actual:
        print("FAIL: no test results found in %s" % results_dir)
        return 1
    recorded = {test: cells[mode] for test, cells in rows.items() if cells[mode] != "-"}
    problems = notes = 0
    lines = []
    if not recorded:
        lines.append("FAIL: the list of %s records nothing for mode %s: write it from a reviewed run" % (label, mode))
        problems += 1
    for test in sorted(set(recorded) | set(actual)):
        if test in recorded and test not in actual:
            lines.append("FAIL %s: missing case (listed, not in the results)" % test)
            problems += 1
        elif test in actual and test not in recorded:
            outcome = actual[test]
            # Not recorded for this mode (absent, or a "-" cell): judged like an unlisted case.
            if outcome == "pass" or outcome.startswith("fixed:"):
                lines.append("NOTE %s: not in the list (passed): update the list" % test)
                notes += 1
            elif outcome == "fail":
                lines.append("FAIL %s: case failed (not in the list)" % test)
                problems += 1
            elif outcome.startswith("skip:"):
                lines.append("FAIL %s: unlisted skip (category: %s)" % (test, outcome[5:]))
                problems += 1
            else:
                lines.append("FAIL %s: unlisted open-finding failure (%s)" % (test, outcome.split(":", 2)[1]))
                problems += 1
        elif test in recorded:
            result = compare(test, recorded[test], actual[test])
            if result:
                lines.append("%s %s" % result)
                if result[0] == "FAIL":
                    problems += 1
                else:
                    notes += 1
    for line in lines:
        print(line)
    print("expected-results (%s, %s): %d cases checked, %d problems, %d notes"
          % (label, mode, len(recorded), problems, notes))
    return 1 if problems else 0


def trimmed_open_cell(existing, outcome):
    """True when `existing` is an open cell whose finding is the run's and whose signature is a prefix of the run's."""
    if not (existing.startswith("open:") and outcome.startswith("open:")):
        return False
    _, finding, prefix = (existing.split(":", 2) + ["", ""])[:3]
    _, found, seen = (outcome.split(":", 2) + ["", ""])[:3]
    return finding == found and seen.startswith(prefix)


def write(results_dir, label, mode, lists_dir):
    path = list_path(label, lists_dir)
    actual = observed(results_dir)
    if not actual:
        raise UsageError("no test results found in %s" % results_dir)
    rows = read_list(path) if os.path.isfile(path) else {}
    other = MODES[1] if mode == MODES[0] else MODES[0]
    result = {}
    failed = []
    replaced = []
    for test, outcome in actual.items():
        cells = dict(rows.get(test, {"exclusive": "-", "shared": "-"}))
        if outcome == "fail":
            failed.append(test)  # keep the old cell: a failing case is not an expectation
        elif outcome.startswith("fixed:"):
            cells[mode] = "pass"
        else:
            existing = cells[mode]
            if trimmed_open_cell(existing, outcome):
                pass  # keep the reviewed, shorter cell: it still matches
            else:
                if existing.startswith("open:") and outcome.startswith("open:") and existing != outcome:
                    replaced.append((test, existing.split(":", 2)[1], outcome.split(":", 2)[1]))
                cells[mode] = outcome
        result[test] = cells
    for test, cells in rows.items():
        if test not in actual:
            result[test] = {mode: "-", other: cells[other]}
    result = {t: c for t, c in result.items() if c["exclusive"] != "-" or c["shared"] != "-"}
    write_list(path, result)
    print("expected-results: wrote %s: %d cases, mode %s updated from %s" % (path, len(result), mode, results_dir))
    for test, was, now in sorted(replaced):
        print("REPLACED %s: open-finding cell of %s replaced (%s)"
              % (test, mode, was if was == now else "%s -> %s" % (was, now)))
    for test in sorted(failed):
        print("WARNING %s: case failed, its %s cell was not updated" % (test, mode))
    return 0


def main(argv):
    parser = argparse.ArgumentParser(description=__doc__.split("\n")[0])
    parser.add_argument("command", choices=("check", "write"))
    parser.add_argument("results_dir")
    parser.add_argument("label")
    parser.add_argument("mode", choices=MODES)
    parser.add_argument("--lists-dir", default=LISTS_DIR, help="folder of the lists (default: expected-results/ next to this script)")
    try:
        args = parser.parse_args(argv)
    except SystemExit as exit_:
        return 2 if exit_.code else 0
    try:
        if not os.path.isdir(args.results_dir):
            raise UsageError("not a folder: %s" % args.results_dir)
        run = check if args.command == "check" else write
        return run(args.results_dir, args.label, args.mode, args.lists_dir)
    except UsageError as error:
        print("expected-results: %s" % error, file=sys.stderr)
        return 2
    except ET.ParseError as error:
        print("FAIL: a JUnit report cannot be read: %s" % error)
        return 1


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
