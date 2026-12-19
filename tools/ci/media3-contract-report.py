#!/usr/bin/env python3
"""Report of the Media3 contract tests from the JUnit XML files Gradle wrote.

Reads app/build/test-results/**/TEST-*.xml (or the directories given as arguments) and writes a Markdown report to
$GITHUB_STEP_SUMMARY when it is set, else to standard output. It lists:

- known upstream failures: tests annotated @KnownUpstreamDefect that failed on a listed Media3 version; the rule turns
  them into skipped tests whose message starts with "KNOWN UPSTREAM DEFECT" (one ::warning per test);
- unexpected passes: an annotated test that passed on a listed version, the defect may be fixed (one ::warning each);
- passes on unlisted versions: an annotated test that passed on a Media3 version the annotation does not list
  (one ::warning each);
- blocking failures in package com.gesaracino.cithara.media3contract (they already fail `check`).

It always exits 0: blocking is done by the test task. Python 3 standard library only, no network.
Run locally with: python3 tools/ci/media3-contract-report.py
"""
import glob
import os
import re
import sys
import xml.etree.ElementTree as ET

PACKAGE = "com.gesaracino.cithara.media3contract"
KNOWN = re.compile(r"KNOWN UPSTREAM DEFECT (\S+) \((.*); Media3 (\S+)\): (.*)", re.S)
MARKER = re.compile(r"MEDIA3-CONTRACT (UNEXPECTED-PASS|PASS-ON-UNLISTED-VERSION) id=(\S+) test=(\S+) media3=(\S+) issue=(.*)")


def cell(text):
    return " ".join(str(text).split()).replace("|", "\\|")


def short(text, limit=220):
    text = " ".join(str(text).split())
    return text if len(text) <= limit else text[: limit - 1] + "…"


FLAVOURS = re.compile(r"test(Full|Libre|Play)\w*UnitTest$")


def flavour_of(variant):
    m = FLAVOURS.match(variant)
    return m.group(1).lower() if m else (variant or "?")


def group(rows, key_len):
    """Rows whose first key_len columns are equal become one row; the last column (variant) lists the flavours."""
    grouped = {}
    for row in rows:
        grouped.setdefault(row[:key_len], []).append(flavour_of(row[-1]))
    return [key + (", ".join(sorted(set(v))),) for key, v in grouped.items()]


def variant_of(path):
    parts = path.replace("\\", "/").split("/")
    return parts[parts.index("test-results") + 1] if "test-results" in parts and parts.index("test-results") + 1 < len(parts) - 1 else ""


def main(argv):
    roots = argv[1:] or ["app/build/test-results"]
    files = sorted({f for r in roots for f in glob.glob(os.path.join(r, "**", "TEST-*.xml"), recursive=True)})
    known, unexpected, unlisted, blocking = [], [], [], []
    contract_cases = 0
    for path in files:
        try:
            suite = ET.parse(path).getroot()
        except ET.ParseError as e:
            print("::warning title=Media3 contract report::cannot parse %s: %s" % (path, e))
            continue
        variant = variant_of(path)
        for marker in MARKER.finditer("".join(el.text or "" for el in suite.iter("system-out"))):
            row = (marker.group(3), marker.group(2), marker.group(5).strip(), marker.group(4), variant)
            (unexpected if marker.group(1) == "UNEXPECTED-PASS" else unlisted).append(row)
        for case in suite.iter("testcase"):
            cls, name = case.get("classname", ""), case.get("name", "")
            in_package = cls.startswith(PACKAGE + ".")
            contract_cases += in_package
            test = "%s#%s" % (cls.rsplit(".", 1)[-1], name)
            skipped = case.find("skipped")
            if skipped is not None and "KNOWN UPSTREAM DEFECT" in (skipped.get("message") or ""):
                m = KNOWN.search(skipped.get("message"))
                row = (test, m.group(1), m.group(2), m.group(3), short(m.group(4)), variant) if m else (test, "?", "?", "?", short(skipped.get("message")), variant)
                known.append(row)
            elif in_package:
                for kind in ("failure", "error"):
                    bad = case.find(kind)
                    if bad is not None:
                        blocking.append((test, short(bad.get("message") or kind), variant))

    # One row per test, defect and Media3 version (known: also per message); the flavours are a column.
    known = group([(t, d, i, v, m, var) for t, d, i, v, m, var in known], 5)
    unexpected = group(unexpected, 4)
    unlisted = group(unlisted, 4)
    blocking = group(blocking, 2)

    out = ["## Media3 contract report", ""]
    out.append("%d test result file(s) read, %d contract test case(s) in `%s`." % (len(files), contract_cases, PACKAGE))
    if not files:
        out.append("")
        out.append("No test results found (run `./gradlew :app:testFullDebugUnitTest` first).")

    def table(title, header, rows, empty):
        out.extend(["", "### " + title, ""])
        if not rows:
            out.append(empty)
            return
        out.append("| " + " | ".join(header) + " |")
        out.append("|" + "---|" * len(header))
        for row in rows:
            out.append("| " + " | ".join(cell(c) for c in row) + " |")

    table("Known upstream failures (skipped, not passed)", ["Test", "Defect", "Issue", "Media3", "Message", "Flavours"], known, "None.")
    table("Unexpected passes (review: the defect may be fixed upstream)", ["Test", "Defect", "Issue", "Media3", "Flavours"], unexpected, "None.")
    table("Passes on unlisted Media3 versions (review the annotation)", ["Test", "Defect", "Issue", "Media3", "Flavours"], unlisted, "None.")
    table("Blocking failures in the contract package (these fail `check`)", ["Test", "Message", "Flavours"], blocking, "None.")
    text = "\n".join(out) + "\n"

    summary = os.environ.get("GITHUB_STEP_SUMMARY")
    if summary:
        with open(summary, "a", encoding="utf-8") as f:
            f.write(text)
    else:
        sys.stdout.write(text)
    for test, defect, issue, version, message, variant in known:
        print("::warning title=Known upstream defect::%s %s on Media3 %s (%s): %s [%s]" % (defect, test, version, issue, message, variant))
    for test, defect, issue, version, variant in unexpected:
        print("::warning title=Media3 contract unexpected pass::%s %s passed on Media3 %s (%s): the defect may be fixed, review the annotation [%s]" % (defect, test, version, issue, variant))
    for test, defect, issue, version, variant in unlisted:
        print("::warning title=Media3 contract pass on unlisted version::%s %s passed on Media3 %s, a version its annotation does not list (%s): review the annotation [%s]" % (defect, test, version, issue, variant))
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv))
