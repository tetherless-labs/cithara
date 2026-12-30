#!/usr/bin/env python3
"""The behavioural baseline check: the approved specifications (docs/testing/specifications/, see README.md there)
against the tests that protect them. Python 3, standard library only, no network, no Gradle inside.

  python3 -B tools/ci/spec_baseline.py COMMAND
    static    without test results: format, rules of state, coverage and open work, named tests exist, every ADR
              invariant is covered; the specifications, what stands outside their blocks and the marked tests of the
              named classes equal baseline.tsv and scenarios.tsv
    results [--results DIR] [--flavours full,libre,play]
              after ./gradlew check: every named scenario ran in each of its flavours, and how it ended
    accept [--results DIR]
              rewrites the two tables and prints one line for every difference; --results records numbers of cases
    closure [--results DIR] [--flavours full,libre,play] [--servers DIR]
              which specifications marked `test required first` are not settled yet, and why; --servers holds real
              runs, one folder for each server as tools/api-compat/run-integration.sh leaves them; not part of CI
    report COMMIT
              what changed against a commit: specifications, named tests, the protection itself; never fails

Exit status: 0 nothing wrong, 1 the check fails, 2 bad usage. Only "passed" is a pass: a known deviation, an
observation, a pending revalidation and a named gap are each listed and counted on their own.

`Not settled` (some specifications only) says that State and Coverage are not public: it is never a pass, no marked test
may name such a specification, and a change from or to it is a difference of its own.

The record of the HTTP client (specification BS-008-005) is read on every run, because Gradle reuses an unchanged test:
an incomplete, too long or overdue pending entry blocks, and every change of the record is a difference.

`correction planned` and `verification planned` are marks: this check does not prove the entry behind them; the
maintainer's local check does.

Limits: this is detection, not prevention, and whoever writes the files can get round it.
- A passing test with an empty or weakened body passes. No check here reads an assertion.
- Text, test and tables can be lowered in one commit (`accept`); the diff of the tables and `report` are the trace.
- The steps of the workflow can be removed, and this script can be edited.
- A test of a specification that is neither Compliant nor Not applicable can be marked as a deviation or an
  observation and accepted; the table and the summary show it, and it is no pass.
- Of a marker the text at the annotation is compared, not a value that a string template takes from elsewhere.
- A parameterized case that is replaced by another one keeps the number; numbers not yet recorded protect nothing.
- The sources are read with regular expressions: only classes declared at the start of a line can be named, and a
  switched-off test is seen by `results` only. `results` sees what really ran.
- Tests on real servers and devices are not run here: for servers only the committed expected results are read,
  for devices only that the test method exists.
"""

import argparse
import collections
import datetime
import glob
import hashlib
import importlib.util
import os
import re
import subprocess
import sys
import xml.etree.ElementTree as ET

ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
SPEC_DIR = "docs/testing/specifications"
BASELINE_HEADER = ("specification", "file", "text", "state", "coverage", "open_work", "scenarios", "gaps", "names")
SCENARIOS_HEADER = ("class", "source_set", "cases", "methods", "marks")
FLAVOURS = ("full", "libre", "play")
SOURCE_SETS = {"test": FLAVOURS, "sharedTest": FLAVOURS, "testFull": ("full",), "testPlay": ("play",),
               "androidTest": (), "androidTestFull": ()}
SERVER_PACKAGE = "com.gesaracino.cithara.servertest"

NEEDS_DESTINATION = ("Partially compliant", "Non-compliant", "Not verified")
HIDDEN = "Not settled"  # State and Coverage that are not public
HIDDEN_WORK = "remaining work planned"
# Only these may use it (security-relevant, decided by the maintainer).
HIDDEN_SPECS = tuple("BS-004-0%s" % n for n in ("07", "08", "09", "10", "13", "14", "15"))
STATES = ("Compliant", "Not applicable") + NEEDS_DESTINATION + (HIDDEN,)
COVERAGES = ("Adequate", "Incomplete", "Ineffective", "Missing", "Manual review required", HIDDEN)

# The record of the HTTP client; its other rules are in HttpClientVersionRules.kt, which sees the versions in use.
RECORD = "app/src/test/resources/http-client/http-client-validation.properties"
RECORD_SPEC = "BS-008-005"
LIBRARIES = ("okhttp", "retrofit", "media3-datasource-okhttp", "okio")
FIRST_REFERENCE = dict(zip(LIBRARIES, ("5.0.0-alpha.14", "2.11.0", "1.11.1", "3.9.0")))
MAXIMUM_PENDING_DAYS = 30
# A change that is not clearly to a higher rank counts as lowered.
STATE_RANK = {"Compliant": 3, "Partially compliant": 2, "Not verified": 1, "Non-compliant": 0}
COVERAGE_RANK = {"Adequate": 3, "Incomplete": 2, "Ineffective": 1, "Manual review required": 1, "Missing": 0}
DESTINATIONS = ("correction planned", "verification planned")
REQUIRED_FIRST = "test required first"
OPEN_WORK = DESTINATIONS + (REQUIRED_FIRST, "test planned", HIDDEN_WORK)
MARK_SENTENCE = ("`correction planned` and `verification planned` are marks: this check does not prove the entry "
                 "behind them; the maintainer's local check does.")

HEAD_RE = re.compile(r"^### (BS-(\d{3})-\d{3}): (\S.*)$")
FILE_RE = re.compile(r"^(ADR-\d{3}|other-decisions)\.md$")
RULE_ROWS = ["Rule", "State", "Coverage", "Open work", "Scenarios"]
HEADINGS = ("**Given**", "**When**", "**Then**", "**Postconditions:**", "**Failure and recovery:**", "**Limits:**")
ITEM_RE = re.compile(r"(?:``\s*(.*?)\s*``|`([^`]*)`|(Review)\b"
                     r"|(Gap:\s*\S.*?(?=$|, (?=`\w+(?:#\w+)?`(?:, |$)|`?Review|`{0,2} ?Gap:))))(?:, |$)")
SCENARIO_RE = re.compile(r"^([A-Za-z_]\w*)(?:#([A-Za-z_]\w*))?$")

# Test sources: comments out and strings as fingerprints, then classes at the start of a line, @Test and the markers.
NOISE_RE = re.compile(r'""".*?"""+|"(?:\\.|\$\{(?:[^{}]|\{[^{}]*\})*\}|[^"\\\n])*"|\'(?:\\.|[^\'\\\n])+\''
                      r"|//[^\n]*|/\*.*?\*/", re.S)
CLASS_RE = re.compile(r"^(?:@[\w.]+(?:\([^()]*\))?[ \t]+)*(?:(?:public|private|internal|protected|open|abstract"
                      r"|final|sealed|data|enum|value|annotation)[ \t]+)*(?:class|interface|object)[ \t]+(\w+)", re.M)
METHOD = r"\b(?:fun|void)\s+(?:<[^>]*>\s*)?`?(\w+)"
TEST_RE = re.compile(r"@(?:[\w.]*\.)?Test\b.*?" + METHOD, re.S)
MARK_RE = re.compile(r"@(?:[\w.]*\.)?(KnownDeviation|Observation)\s*\((.*?)\)(?=.*?" + METHOD + ")", re.S)
MARKERS = {"KnownDeviation": "deviation", "Observation": "observation"}

# A skip message starts with the words of the outcome, perhaps after the name of the exception class.
MARKED_RE = re.compile(
    r"^(?:[\w.$]+(?:Exception|Error): )?"
    r"((KNOWN DEVIATION|OBSERVATION|REVALIDATION PENDING) (BS-\d{3}-\d{3})\b.*)", re.S)
OUTCOMES = {"KNOWN DEVIATION": "deviation", "OBSERVATION": "observation",
            "REVALIDATION PENDING": "revalidation pending"}


class UsageError(Exception):
    pass


def read_text(path):
    with open(path, encoding="utf-8") as handle:
        return handle.read()


def clip(text, limit=200):
    text = " ".join(str(text).split())
    return text if len(text) <= limit else text[: limit - 3] + "..."


def digest(text, length=16):
    return hashlib.sha256(text.encode("utf-8")).hexdigest()[:length]


def fail(title, errors):
    print("%s: %d problem(s)" % (title, len(errors)))
    for error in errors:
        print("  " + error)
    return 1


# --- Specifications

class Spec:
    def __init__(self, identifier, title, filename):
        self.id, self.title, self.file = identifier, title, filename
        self.rule = self.state = self.coverage = ""
        self.open, self.gaps = [], []
        self.remarks = []  # the sentences after the word of State and of Coverage
        self.names = []  # (class, method or "")
        self.review = False
        self.sections = {}  # heading -> lines, in the order of the block

    def fingerprint(self):
        parts = [self.title, self.rule] + [heading + " " + " ".join(lines) for heading, lines in self.sections.items()]
        return digest("\n".join(" ".join(p.split()) for p in parts + self.remarks))

    def name_list(self):
        names = {cls + ("#" + method if method else "") for cls, method in self.names}
        return sorted(names | ({"Review"} if self.review else set()))


def parse_scenarios(spec, cell, errors):
    position = 0
    while True:
        found = ITEM_RE.match(cell, position)
        token = next((g for g in found.groups() if g is not None), "") if found else ""
        name = SCENARIO_RE.match(token)
        if token == "Review":
            spec.review = True
        elif token.startswith("Gap:") and token[4:].strip():
            spec.gaps.append(" ".join(token[4:].split()))
        elif name:
            spec.names.append((name.group(1), name.group(2) or ""))
        else:
            errors.append("%s: cannot read the scenarios from %r: `Class`, `Class#method`, Review or Gap: ..., "
                          "separated by \", \"" % (spec.id, clip(cell[position:], 80)))
            return
        position = found.end()
        if position >= len(cell):
            return


def parse_table(spec, table, errors):
    rows = [re.match(r"^\| \*\*([^*]+)\*\* \| (.*) \|$", line) for line in table[2:]]
    if table[:2] != ["| | |", "| --- | --- |"] or [r and r.group(1) for r in rows] != RULE_ROWS:
        errors.append("%s: the table must be `| | |`, `| --- | --- |` and the rows %s, in this order"
                      % (spec.id, ", ".join(RULE_ROWS)))
        return
    values = {r.group(1): r.group(2).strip() for r in rows}
    spec.rule = values["Rule"]
    if "](" not in spec.rule and not re.search(r"Decided by the maintainer on \d{4}-\d{2}-\d{2}", spec.rule):
        errors.append("%s: Rule needs a link or \"Decided by the maintainer on YYYY-MM-DD\"" % spec.id)
    for field, allowed in (("State", STATES), ("Coverage", COVERAGES)):
        word = next((w for w in allowed if values[field] == w or values[field].startswith(w + ". ")), "")
        if not word:
            errors.append("%s: unknown %s %r (one of: %s)"
                          % (spec.id, field, clip(values[field], 60), ", ".join(allowed)))
        setattr(spec, field.lower(), word)
        if word and values[field] != word:
            spec.remarks.append(field + values[field][len(word):])
    if values["Open work"] != "none":
        spec.open = values["Open work"].split("; ")
        for term in [t for t in spec.open if t not in OPEN_WORK]:
            errors.append("%s: unknown term in Open work: %r (`none`, or: %s)"
                          % (spec.id, clip(term, 60), "; ".join(OPEN_WORK)))
    parse_scenarios(spec, values["Scenarios"], errors)


def parse_block(spec, lines, errors):
    lines = [line.rstrip() for line in lines if line.strip() and line.strip() != "---"]
    length = next((i for i, line in enumerate(lines) if not line.startswith("|")), len(lines))
    parse_table(spec, lines[:length], errors)
    current = None
    for line in lines[length:]:
        if not re.match(r"^\*\*[^*]+(?::\*\*|\*\*:|\*\*$)", line):
            if current is None:
                errors.append("%s: text outside a section: %r" % (spec.id, clip(line, 60)))
            else:
                current.append(line)
            continue
        # The first three headings stand alone; the text of the others may follow on the same line.
        heading = next((h for i, h in enumerate(HEADINGS)
                        if line == h or (i > 2 and line.startswith(h + " "))), None)
        if heading is None:
            errors.append("%s: unknown heading %r" % (spec.id, clip(line, 60)))
            current = None
            continue
        if any(HEADINGS.index(seen) >= HEADINGS.index(heading) for seen in spec.sections):
            errors.append("%s: %s is repeated or out of order" % (spec.id, heading))
        current = spec.sections.setdefault(heading, [])
        current += [line[len(heading):].strip()] if line != heading else []
    for heading in HEADINGS:
        content = spec.sections.get(heading)
        listed = heading in HEADINGS[:3]
        if (listed and content is None) or (content is not None and not content) or (
                listed and content and not content[0].startswith("- ")):
            errors.append("%s: %s is missing, empty or not a list" % (spec.id, heading))


def parse_specs(files, errors, outside):
    """files: {file name: text} -> {identifier: Spec}; outside gets the fingerprint of the rest of each file."""
    specs = {}
    for filename in sorted(files):
        rest = []
        for part in re.split(r"^(?=#{1,3} )", files[filename], flags=re.M):
            title, _, body = part.partition("\n")
            head = HEAD_RE.match(title)
            if not head:
                rest.append(part)
                if re.match(r"^#{1,3} \W*BS-", title):
                    errors.append("%s: a heading that is not `### BS-nnn-nnn: Title`: %r" % (filename, clip(title, 60)))
                continue
            spec = Spec(head.group(1), head.group(3).strip(), filename)
            if spec.id in specs:
                errors.append("%s: the identifier is used twice" % spec.id)
            specs[spec.id] = spec
            expected = "other-decisions.md" if head.group(2) == "000" else "ADR-%s.md" % head.group(2)
            if filename != expected:
                errors.append("%s: belongs into %s, not %s" % (spec.id, expected, filename))
            parse_block(spec, body.splitlines(), errors)
        outside[filename] = digest(" ".join(" ".join(rest).split()))
    return specs


def check_rules(specs, errors):
    for spec in specs.values():
        if not spec.state or not spec.coverage:
            continue
        hidden = [spec.state == HIDDEN, spec.coverage == HIDDEN]
        if any(hidden) or HIDDEN_WORK in spec.open:
            if spec.id not in HIDDEN_SPECS:
                errors.append("%s: `%s` and `%s` are only for %s" % (spec.id, HIDDEN, HIDDEN_WORK,
                                                                    ", ".join(HIDDEN_SPECS)))
            if not all(hidden) or spec.remarks or set(spec.open) - {REQUIRED_FIRST} != {HIDDEN_WORK}:
                errors.append("%s: `%s` stands for State and Coverage together, without a further sentence, with the "
                              "open work `%s` and at most `%s` beside it"
                              % (spec.id, HIDDEN, HIDDEN_WORK, REQUIRED_FIRST))
            continue
        needs = spec.state in NEEDS_DESTINATION
        destination = any(term in spec.open for term in DESTINATIONS)
        if needs and not destination:
            errors.append("NO DESTINATION %s: state %s needs `correction planned` or `verification planned`; "
                          "`test planned` and `test required first` do not count" % (spec.id, spec.state))
        if destination and not needs:
            errors.append("%s: state %s cannot have `correction planned` or `verification planned`"
                          % (spec.id, spec.state))
        covered = REQUIRED_FIRST in spec.open or "test planned" in spec.open or (needs and destination)
        if spec.coverage != "Adequate" and not covered:
            errors.append("NO DESTINATION %s: coverage %s needs `test required first`, `test planned` or a planned "
                          "correction or verification" % (spec.id, spec.coverage))
        if spec.coverage in ("Adequate", "Incomplete") and not spec.names and not spec.review:
            errors.append("%s: coverage %s needs a scenario; a gap is not one" % (spec.id, spec.coverage))


def check_invariants(root, specs):
    """Every invariant of the ADRs has a specification or a gap, and the links of the Rule rows resolve."""
    errors, invariants, covered = [], set(), set()
    for path in glob.glob(os.path.join(root, "docs/architecture/decisions/ADR-*.md")):
        invariants |= set(re.findall(r"^\|\s*\*\*(\d{3}-\d+)\*\*", read_text(path), re.M))
    for spec in specs.values():
        linked = set(re.findall(r"\[(\d{3}-\d+)\]\(", spec.rule))
        covered |= linked
        errors += ["%s: no ADR holds the invariant %s" % (spec.id, i) for i in sorted(linked - invariants)]
        errors += ["%s: the link %s leads to no file" % (spec.id, target)
                   for target in re.findall(r"\]\(([^)#\s]+)", spec.rule)
                   if "://" not in target and not os.path.isfile(os.path.join(root, SPEC_DIR, target))]
    register = os.path.join(root, "docs/testing/REGRESSION_COVERAGE.md")
    for line in read_text(register).splitlines() if os.path.isfile(register) else []:
        if re.match(r"^\|\s*\*\*RC-\d+\*\*\s*\|", line):
            covered |= set(re.findall(r"\b\d{3}-\d+\b", line.rstrip("| ").rsplit("|", 1)[-1]))
    return errors + ["invariant %s: no specification and no gap in the coverage register" % i
                     for i in sorted(invariants - covered)]


# --- Test sources

Declaration = collections.namedtuple("Declaration", "source_set package tests supertypes arguments")
TestClass = collections.namedtuple("TestClass", "source_set jvm_name methods explicit marks")


def code_only(text):
    return NOISE_RE.sub(lambda m: " " if m.group().startswith("/") else '"%s"' % digest(m.group(), 8), text)


def declarations(root):
    """{simple name: [Declaration]} of the classes of the test sources; nested classes count for the outer one."""
    found = collections.defaultdict(list)
    for source_set in SOURCE_SETS:
        for path in glob.glob(os.path.join(root, "app/src", source_set, "*", "**", "*.*"), recursive=True):
            if not path.endswith((".kt", ".java")):
                continue
            code = code_only(read_text(path))
            package = re.search(r"^[ \t]*package[ \t]+([\w.]+)", code, re.M)
            starts = list(CLASS_RE.finditer(code))
            for match, following in zip(starts, starts[1:] + [None]):
                body = code[match.end(): following.start() if following else len(code)]
                header, count = body[:2000], 1
                while count:
                    header, count = re.subn(r"\([^()]*\)", "", header)
                supertypes = re.findall(r"(?:[:,]|\bextends\b)\s*(?:\w+\.)*([A-Z]\w*)", header.split("{")[0])
                tests = dict.fromkeys(TEST_RE.findall(body), "")  # method -> "kind:fingerprint of the marker"
                marked = {}  # method -> the arguments of its marker, strings as fingerprints
                for marker, arguments, method in MARK_RE.findall(body):
                    if method in tests:
                        marked[method] = arguments
                        written = not re.sub(r'"\w{8}"|\w+\s*=|[\s,+]', "", arguments)
                        mark = digest(re.sub(r"\s|,\s*$", "", arguments), 8) if written else "-"
                        tests[method] = MARKERS[marker] + ":" + mark
                found[match.group(1)].append(Declaration(
                    source_set, package.group(1) if package else "", tests, supertypes, marked))
    return found


def test_methods(index, declaration, seen):
    """{test method: its marker or ""} of a class and of its base classes, found by their simple names."""
    methods = {}
    for name in declaration.supertypes:
        for parent in index.get(name, []):
            if parent not in seen.get(name, []):
                seen.setdefault(name, []).append(parent)
                methods.update(test_methods(index, parent, seen))
    methods.update(declaration.tests)
    return methods


def named_classes(specs, index, errors):
    """{class name: TestClass} for every class the specifications name."""
    named = collections.defaultdict(list)
    for spec in specs.values():
        for cls, method in spec.names:
            named[cls].append((method, spec.id))
    classes = {}
    for name in sorted(named):
        users = ", ".join(sorted({identifier for _, identifier in named[name]})[:5])
        candidates = index.get(name, [])
        methods = test_methods(index, candidates[0], {}) if len(candidates) == 1 else {}
        if not methods:
            errors.append("MISSING CLASS %s (named by %s): the test sources must hold exactly one class of this name "
                          "with test methods, found %d" % (name, users, len(candidates)))
            continue
        package = candidates[0].package
        server = package == SERVER_PACKAGE or package.startswith(SERVER_PACKAGE + ".")
        counted, explicit = set(), set()
        for method, identifier in named[name]:
            if not method:
                counted.update(methods)
            elif method in methods:
                counted.add(method)
                explicit.add(method)
            else:
                errors.append("MISSING METHOD %s#%s (named by %s): no such test method" % (name, method, identifier))
        marks = {method: methods[method] for method in counted if methods[method]}
        errors += ["%s#%s: write the arguments of its marker out as text, so that a change shows" % (name, method)
                   for method, mark in sorted(marks.items()) if mark.endswith(":-")]
        classes[name] = TestClass("servertest" if server else candidates[0].source_set, package + "." + name,
                                  counted, explicit, marks)
    return classes


def check_hidden_marks(specs, index, errors):
    """No marker of any test names a specification whose state is not public. `results` sees what is not literal."""
    hidden = {digest('"%s"' % s.id, 8): s.id for s in specs.values() if s.state == HIDDEN}
    for name, found in sorted(index.items()):
        for declaration in found:
            for method, arguments in sorted(declaration.arguments.items()):
                errors += ["%s#%s: its marker names %s, whose status is not public; such a test stays out of the "
                           "repository" % (name, method, hidden[text])
                           for text in re.findall(r'"(\w{8})"', arguments) if text in hidden]


# --- The record of the HTTP client

def read_record(root, today):
    """({key: value} or None without the file, problems, message of a valid pending entry or "")."""
    path = os.path.join(root, RECORD)
    if not os.path.isfile(path):
        return None, [], ""
    values, problems = {}, []
    for line in read_text(path).splitlines():
        if not line.strip() or line.lstrip()[0] in "#!":
            continue
        # Only the plain form, so that this check and java.util.Properties cannot read the file differently.
        entry = re.match(r"^[ \t]*([\w.-]+)[ \t]*=([^\\]*)$", line)
        if not entry or entry.group(1) in values:
            problems.append("cannot read the line %r (only `key=value`, each key once)" % clip(line, 60))
        else:
            values[entry.group(1)] = entry.group(2).strip()
    pending = ""
    if any(key.startswith("pending.") for key in values):
        fields = LIBRARIES + ("reason", "owner", "approved", "since", "until")
        problems += ["pending.%s is missing" % f for f in fields if not values.get("pending." + f)]
        dates = {}
        for field in ("since", "until"):
            text = values.get("pending." + field)
            try:
                if text:
                    if not re.match(r"^\d{4}-\d{2}-\d{2}$", text):
                        raise ValueError
                    dates[field] = datetime.date.fromisoformat(text)
            except ValueError:
                problems.append("pending.%s is not an ISO date" % field)
        since, until = dates.get("since"), dates.get("until")
        if since and since > today:
            problems.append("pending.since is in the future")
        if since and until and until > since + datetime.timedelta(days=MAXIMUM_PENDING_DAYS):
            problems.append("pending.until is more than %d days after pending.since" % MAXIMUM_PENDING_DAYS)
        if until and today > until:
            problems.append("the revalidation is overdue: owner %s, until %s"
                            % (values.get("pending.owner") or "none", until))
        if not problems:
            pending = ("%s: revalidation pending (not a pass, no authorization to release): owner %s, until %s, "
                       "approved by %s" % (RECORD_SPEC, values["pending.owner"], until, values["pending.approved"]))
    return values, ["%s: the record of the HTTP client (%s): %s" % (RECORD_SPEC, RECORD, p) for p in problems], pending


# --- State of the tree, tables, differences

def baseline_rows(specs, outside):
    # One row for each file, for what stands outside its blocks; the columns of a specification are empty there.
    rows = {name: dict(zip(BASELINE_HEADER, (name, name, text, "-", "-", "none", "0", "0", "-")))
            for name, text in outside.items()}
    for spec in specs.values():
        names = spec.name_list()
        rows[spec.id] = dict(zip(BASELINE_HEADER, (
            spec.id, spec.file, spec.fingerprint(), spec.state, spec.coverage,
            "; ".join(t for t in OPEN_WORK if t in spec.open) or "none",
            str(len(names)), str(len(spec.gaps)), " ".join(names) or "-")))
    return rows


class State:
    def __init__(self, root):
        self.root, self.errors = root, []
        paths = glob.glob(os.path.join(root, SPEC_DIR, "*.md"))
        files = {os.path.basename(p): read_text(p) for p in paths if FILE_RE.match(os.path.basename(p))}
        self.outside = {}
        self.specs = parse_specs(files, self.errors, self.outside)
        if not self.specs:
            self.errors.append("no specification found in %s" % SPEC_DIR)
        check_rules(self.specs, self.errors)
        self.index = declarations(root)
        self.classes = named_classes(self.specs, self.index, self.errors)
        check_hidden_marks(self.specs, self.index, self.errors)
        self.record, problems, self.pending = read_record(root, datetime.date.today())
        self.errors += problems
        first = self.record is not None and not any(k.startswith("pending.") for k in self.record) and all(
            self.record.get("reference." + library) == version for library, version in FIRST_REFERENCE.items())
        self.unchanged = "HTTP client: no change since the first record; not revalidated" if first else ""

    def rows(self):
        """The rows of baseline.tsv as the tree has them: the specifications and the record of the HTTP client."""
        rows = baseline_rows(self.specs, self.outside)
        if self.record is not None:
            name = os.path.basename(RECORD)
            text = digest("\n".join("%s=%s" % item for item in sorted(self.record.items())))
            rows[name] = dict(zip(BASELINE_HEADER, (name, RECORD, text, "-", "-", "none", "0", "0", "-")))
        return rows

    def scenario_rows(self, recorded):
        """The rows of scenarios.tsv as the tree has them; the numbers of cases stay as recorded."""
        return {name: dict(zip(SCENARIOS_HEADER, (name, c.source_set, recorded.get(name, {}).get("cases", "-"),
                                                  " ".join(sorted(c.methods)) or "-",
                                                  " ".join("%s=%s" % m for m in sorted(c.marks.items())) or "-")))
                for name, c in self.classes.items()}

    def table_path(self, name):
        return os.path.join(self.root, SPEC_DIR, name)

    def table(self, name, header, errors):
        """{first column: row} of baseline.tsv or scenarios.tsv; empty, with an error, when it cannot be used."""
        path = self.table_path(name)
        if not os.path.isfile(path):
            errors.append("%s is missing: run `accept`" % name)
            return {}
        lines = [line.split("\t") for line in read_text(path).splitlines()]
        rows = {line[0]: dict(zip(header, line)) for line in lines[1:]}
        if (not lines or tuple(lines[0]) != header or len(rows) != len(lines) - 1
                or any(len(line) != len(header) for line in lines)):
            errors.append("%s: not a table with the columns %s and one line each" % (name, " ".join(header)))
            return {}
        return rows

    def write_table(self, name, header, rows):
        temp = self.table_path(name) + ".tmp"
        with open(temp, "w", encoding="utf-8", newline="\n") as handle:
            handle.write("\t".join(header) + "\n")
            for key in sorted(rows):
                handle.write("\t".join(rows[key][column] for column in header) + "\n")
        os.replace(temp, self.table_path(name))


def words(cell):
    return set() if cell in ("-", "") else set(cell.split(" "))


def pairs(cell):
    return {} if cell == "-" else dict(part.split("=", 1) for part in cell.split(" "))


def case_numbers(cell):
    return {key: int(value) for key, value in pairs(cell).items()}


def marker_differences(name, before, after):
    kinds = {outcome: title for title, outcome in OUTCOMES.items()}
    for method in sorted(set(before) | set(after)):
        old, new = before.get(method), after.get(method)
        if old != new:
            word = "UNMARKED" if not new else "MARKED" if not old else "MARKER CHANGED"
            yield "%s %s#%s %s" % (word, name, method, kinds[(new or old).split(":")[0]])


def differences(old_specs, specs, old_classes, classes):
    """(one line for each difference of the two tables, new methods of classes that are already recorded)."""
    lines, added = [], []
    for key in sorted(set(old_specs) | set(specs)):
        if key not in old_specs or key not in specs:
            lines.append("ADDED %s (%s)" % (key, specs[key]["file"]) if key in specs else "REMOVED %s" % key)
            continue
        a, b = old_specs[key], specs[key]
        if a["text"] != b["text"]:
            lines.append("REWORDED %s" % key)
        for column, ranks in (("state", STATE_RANK), ("coverage", COVERAGE_RANK)):
            if a[column] != b[column]:
                if HIDDEN in (a[column], b[column]):  # neither higher nor lower: the other word was or will be public
                    word = "STATUS HIDDEN" if b[column] == HIDDEN else "STATUS SHOWN"
                else:
                    word = "RAISED" if ranks.get(b[column], -1) > ranks.get(a[column], 99) else "LOWERED"
                lines.append("%s %s %s %s -> %s" % (word, key, column, a[column], b[column]))
        if a["open_work"] != b["open_work"]:
            if (REQUIRED_FIRST in a["open_work"].split("; ") and REQUIRED_FIRST not in b["open_work"].split("; ")
                    and b["coverage"] != "Adequate"):
                lines.append("REQUIREMENT DROPPED %s (`%s` removed, coverage %s)"
                             % (key, REQUIRED_FIRST, b["coverage"]))
            lines.append("OPEN WORK %s %s -> %s" % (key, a["open_work"], b["open_work"]))
        lines += ["SCENARIO LOST %s (%s)" % (n, key) for n in sorted(words(a["names"]) - words(b["names"]))]
        lines += ["SCENARIO ADDED %s (%s)" % (n, key) for n in sorted(words(b["names"]) - words(a["names"]))]
        if a["gaps"] != b["gaps"]:
            lines.append("GAPS %s %s -> %s" % (key, a["gaps"], b["gaps"]))
    for key in sorted(set(old_classes) | set(classes)):
        lines += marker_differences(key, *[pairs(t.get(key, {}).get("marks", "-")) for t in (old_classes, classes)])
        if key not in old_classes or key not in classes:
            word, row = ("ADDED", classes[key]) if key in classes else ("LOST", old_classes[key])
            lines.append("SCENARIO %s %s (class, %d methods)" % (word, key, len(words(row["methods"]))))
            continue
        a, b = old_classes[key], classes[key]
        lines += ["SCENARIO LOST %s#%s" % (key, m) for m in sorted(words(a["methods"]) - words(b["methods"]))]
        added += ["SCENARIO ADDED %s#%s" % (key, m) for m in sorted(words(b["methods"]) - words(a["methods"]))]
        if a["source_set"] != b["source_set"]:
            lines.append("SOURCE SET %s %s -> %s" % (key, a["source_set"], b["source_set"]))
        before, after = case_numbers(a["cases"]), case_numbers(b["cases"])
        lines += ["FEWER CASES %s %s %d -> %s" % (key, k, before[k], after.get(k, "none"))
                  for k in sorted(before) if after.get(k, 0) < before[k]]
    return lines, added


# --- Test results

def read_flavour(results_dir, flavour):
    """{(class of the JVM, method): [(case, outcome, specification, message)]}, or None without the folder."""
    folder = os.path.join(results_dir, "test%sDebugUnitTest" % flavour.capitalize())
    if not os.path.isdir(folder):
        return None
    cases = collections.defaultdict(list)
    for path in sorted(glob.glob(os.path.join(folder, "TEST-*.xml"))):
        for case in ET.parse(path).getroot().iter("testcase"):
            name, outcome, identifier, message = case.get("name", ""), "passed", None, ""
            bad = [e for e in case if e.tag in ("failure", "error")]
            skipped = case.find("skipped")
            if bad:
                outcome, message = "failed", bad[0].get("message") or ""
            elif skipped is not None:
                outcome, message = "skipped", skipped.get("message") or ""
                marked = MARKED_RE.match(message)
                if marked:
                    message, outcome, identifier = marked.group(1), OUTCOMES[marked.group(2)], marked.group(3)
            # A nested class counts for the class around it.
            key = (case.get("classname", "").split("$")[0], name.split("[", 1)[0])
            cases[key].append((name, outcome, identifier, message))
    return cases


def server_passes(root):
    """(cases listed, cases that pass in at least one list) of the expected results of the real servers."""
    listed, passing = set(), set()
    for path in glob.glob(os.path.join(root, "tools/api-compat/expected-results", "*.tsv")):
        for line in read_text(path).splitlines()[1:]:
            test, *cells = line.split("\t")
            listed.add(test)
            if "pass" in cells:
                passing.add(test)
    return listed, passing


def server_key(cls, method):  # the name of a case in the lists of expected results
    return cls.jvm_name[len(SERVER_PACKAGE) + 1:] + "." + method


class Evaluation:
    """How every named scenario ended."""

    def __init__(self, state, recorded, results_dir, flavours, runs=None):
        """runs: {server: observed outcomes} of real runs, or None when none were given."""
        self.specs, self.recorded = state.specs, recorded
        self.passed = collections.Counter()  # class -> test cases
        # kind -> {(head, message): [flavours]}
        self.found = {kind: {} for kind in ("blocking",) + tuple(OUTCOMES.values())}
        # (class, method or None for the class) -> {why it is not a pass or a known deviation: [flavours]}
        self.problems = {}
        self.deviations = {}  # (class, method) -> [flavours] with a known deviation recorded as such
        self.notes, self.servers, self.devices = [], [], []
        self.results = results = {flavour: read_flavour(results_dir, flavour) for flavour in flavours}
        for flavour in (f for f in flavours if results[f] is None):
            self.block("NO RESULTS flavour %s" % flavour,
                       "no folder test%sDebugUnitTest in %s" % (flavour.capitalize(), results_dir))
        self.marked(results)
        if state.pending:
            self.add("revalidation pending", "HTTP client record", state.pending)
        self.notes += [state.unchanged] if state.unchanged else []
        lists = server_passes(state.root)
        for name, cls in sorted(state.classes.items()):
            row = recorded.get(name, {})
            old_methods = words(row.get("methods", "-"))
            numbers = case_numbers(row.get("cases", "-"))
            if cls.source_set == "servertest":
                self.server(name, cls, numbers, old_methods, runs, *lists)
                continue
            added = sorted(cls.methods - old_methods)
            self.notes += ["new, not in scenarios.tsv yet: %s#%s" % (name, m) for m in added]
            judged = [f for f in SOURCE_SETS[cls.source_set] if f in results]
            for flavour in judged:
                self.flavour(name, cls, flavour, results[flavour], old_methods, numbers)
            if not SOURCE_SETS[cls.source_set]:
                self.devices.append(name)
            if not judged:  # a device class, or none of its flavours is read
                for method in sorted(cls.methods):
                    for flavour in SOURCE_SETS[cls.source_set] or ("device",):
                        self.problem(name, method, "no input", flavour)

    def add(self, kind, head, message, flavour=""):
        entry = self.found[kind].setdefault((head, message), [])
        if flavour and flavour not in entry:
            entry.append(flavour)

    def block(self, head, message, flavour=""):
        self.add("blocking", head, message, flavour)

    def problem(self, name, method, why, flavour=""):
        flavours = self.problems.setdefault((name, method), {}).setdefault(why, [])
        if flavour and flavour not in flavours:
            flavours.append(flavour)

    def refusal(self, outcome, identifier, name, method):
        """Why a test may not report this marked outcome; empty when it may."""
        spec = self.specs.get(identifier)
        if spec and spec.state == HIDDEN:
            return "%s has a status that is not public and allows no marked test" % identifier
        if not spec or not {(name, method), (name, "")} & set(spec.names):
            return "%s does not name this test" % identifier
        if outcome == "revalidation pending":
            return ""
        if spec.state not in NEEDS_DESTINATION:
            return "%s is %s, which allows no %s" % (identifier, spec.state, outcome)
        if not pairs(self.recorded.get(name, {}).get("marks", "-")).get(method, "").startswith(outcome + ":"):
            return "scenarios.tsv does not hold this test as marked: %s" % outcome
        return ""

    def marked(self, results):
        """Known deviations, observations and pending revalidations, of named and of other tests."""
        for flavour, cases in results.items():
            for (classname, method), found in sorted((cases or {}).items()):
                name = classname.rsplit(".", 1)[-1]
                for case, outcome, identifier, message in found:
                    test = "%s#%s" % (name, case)
                    if outcome not in self.found:
                        continue
                    why = self.refusal(outcome, identifier, name, method)
                    if why:
                        self.block("WRONG %s %s" % (outcome.upper(), test), why, flavour)
                    else:
                        self.add(outcome, "%s %s" % (identifier, test), clip(message), flavour)

    def flavour(self, name, cls, flavour, cases, old_methods, numbers):
        """One named class in one flavour. A method that was recorded and is gone is still expected."""
        ran = any(classname == cls.jvm_name for classname, _ in cases or {})
        for method in sorted(cls.methods | old_methods):
            if cases is None:
                self.problem(name, method, "no input", flavour)
                continue
            found = cases.get((cls.jvm_name, method), [])
            if not found:
                self.block("MISSING %s#%s" % (name, method), "did not run", flavour)
                self.problem(name, method, "did not run" if ran else "no input", flavour)
            for case, outcome, identifier, message in found:
                if outcome == "passed":
                    self.passed[name] += 1
                elif outcome == "deviation" and not self.refusal(outcome, identifier, name, method):
                    flavours = self.deviations.setdefault((name, method), [])
                    flavours += [flavour] if flavour not in flavours else []
                else:
                    self.problem(name, method, "wrong marker" if outcome == "deviation" else outcome, flavour)
                    if outcome in ("failed", "skipped"):
                        self.block("%s %s#%s" % (outcome.upper(), name, case), clip(message) or "no message", flavour)
        count = sum(len((cases or {}).get((cls.jvm_name, m), [])) for m in old_methods)
        if cases is not None and count < numbers.get(flavour, 0):
            self.block("FEWER CASES " + name, "%d recorded, %d ran" % (numbers[flavour], count), flavour)
            self.problem(name, None, "did not run" if ran else "no input", flavour)

    def server(self, name, cls, numbers, old_methods, runs, listed, passing):
        """A class of the real servers. `results` reads the committed expected results only; they show no execution."""
        self.servers.append(name)
        counted = (old_methods or cls.methods) | cls.explicit
        self.notes += ["new, not in scenarios.tsv yet: %s#%s" % (name, m) for m in sorted(cls.methods - counted)]
        for method in sorted(counted):
            key = server_key(cls, method)
            if method not in cls.methods or key not in listed:
                self.block("MISSING %s#%s" % (name, method), "no such method, or in no list of expected results")
            elif key not in passing and method in cls.explicit:
                self.block("NEVER PASSES %s#%s" % (name, method), "no list of expected results has it as pass")
            self.real_runs(name, cls, method, runs)
        count = sum(1 for m in cls.methods & counted if server_key(cls, m) in passing)
        if count < numbers.get("servers", 0):
            self.block("FEWER CASES " + name, "%d cases passed on a server, %d now" % (numbers["servers"], count))
        if not count:
            self.block("NEVER PASSES " + name, "no case passes in any list of expected results")

    def real_runs(self, name, cls, method, runs):
        """A case is shown when it passed on a server and failed on none."""
        key, suite = server_key(cls, method), server_key(cls, "")
        ran = [case for outcomes in (runs or {}).values() for case in outcomes]
        cases = sorted({case for case in ran if case == key or case.startswith(key + "[")})
        if not cases:
            self.problem(name, method, "did not run" if any(c.startswith(suite) for c in ran) else "no input")
        for case in cases:
            where = {server: outcomes[case] for server, outcomes in sorted(runs.items()) if case in outcomes}
            failed = [server for server, outcome in where.items() if outcome == "fail"]
            if failed:
                self.problem(name, method, "failed on " + ", ".join(failed))
            elif not any(o == "pass" or o.startswith("fixed:") for o in where.values()):
                found = ["open %s on %s" % (o.split(":")[1], s) for s, o in where.items() if o.startswith("open:")]
                skips = sorted({o[5:] for o in where.values() if o.startswith("skip:")})
                if skips:
                    found.append("skipped %s: %s" % ("elsewhere" if found else "everywhere", ", ".join(skips)))
                self.problem(name, method, ", ".join(found))


def summary(specs, run, flavours):
    def listed(kind):
        return ["%s%s: %s" % (head, " (%s)" % ", ".join(found) if found else "", message)
                for (head, message), found in sorted(run.found[kind].items())]

    sections = [
        ("Blocking problems", listed("blocking")),
        ("Known deviations (expected failures, not passes)", listed("deviation")),
        ("Observations without an assertion (not passes)", listed("observation")),
        ("Revalidations pending (not passes)", listed("revalidation pending")),
        ("Named gaps (no scenario)", ["%s: %s" % (s, g) for s in sorted(specs) for g in specs[s].gaps]),
        ("Server scenarios, not run here (only the committed expected results were read)", run.servers),
        ("Device scenarios, not run here (only that the method exists)", run.devices),
    ]
    out = ["## Behavioural baseline: test results", "",
           "Flavours: %s. %d specification(s)." % (", ".join(flavours), len(specs)), "",
           "| Kind | Number |", "| --- | --- |",
           "| Passed (test cases, counted per flavour) | %d |" % sum(run.passed.values())]
    out += ["| %s | %d |" % (title, len(entries)) for title, entries in sections]
    out += ["", MARK_SENTENCE]
    for title, entries in sections + [("Notes", run.notes)]:
        if entries:
            out += ["", "### " + title, ""] + ["- " + " ".join(entry.split()) for entry in entries]
    out += ["", "<details><summary>Passed, by class</summary>", ""]
    out += ["- %s: %d" % item for item in sorted(run.passed.items())]
    return "\n".join(out + ["", "</details>"]) + "\n"


# --- Commands

def command_static(root, args):
    state = State(root)
    errors = state.errors + check_invariants(root, state.specs)
    unusable = []
    old_specs = state.table("baseline.tsv", BASELINE_HEADER, unusable)
    old = state.table("scenarios.tsv", SCENARIOS_HEADER, unusable)
    errors += unusable
    notes = []
    if not unusable:
        rows = state.rows()
        lines, notes = differences(old_specs, rows, old, state.scenario_rows(old))
        errors += ["differs from the accepted baseline: " + line for line in lines]
    for note in notes:
        print("note: %s (`accept` adds it)" % note)
    print(MARK_SENTENCE)
    for line in (state.pending, state.unchanged):
        if line:
            print(line)
    if errors:
        return fail("Behavioural baseline, static check FAILED", errors)
    print("Behavioural baseline, static check passed: %d specification(s), %d test class(es)."
          % (len(state.specs), len(state.classes)))
    return 0


def command_results(root, args):
    state = State(root)
    errors = list(state.errors)
    run = Evaluation(state, state.table("scenarios.tsv", SCENARIOS_HEADER, errors), args.results, args.flavours)
    for error in errors:
        run.block("BASELINE", error)
    text = summary(state.specs, run, args.flavours)
    print(text, end="")
    if os.environ.get("GITHUB_STEP_SUMMARY"):
        with open(os.environ["GITHUB_STEP_SUMMARY"], "a", encoding="utf-8") as handle:
            handle.write(text)
    return 1 if run.found["blocking"] else 0


def command_accept(root, args):
    state = State(root)
    if state.errors:
        return fail("Nothing was written; correct these first", state.errors)
    if args.results and not os.path.isdir(args.results):
        raise UsageError("no folder %s" % args.results)
    results = {f: read_flavour(args.results, f) for f in FLAVOURS} if args.results else {}
    old_specs = state.table("baseline.tsv", BASELINE_HEADER, [])
    old = state.table("scenarios.tsv", SCENARIOS_HEADER, [])
    specs, classes = state.rows(), state.scenario_rows(old)
    passing = server_passes(root)[1]
    without = []
    for name, cls in sorted(state.classes.items()):
        if cls.source_set == "servertest":
            numbers = {"servers": sum(1 for m in cls.methods if server_key(cls, m) in passing)}
        else:
            flavours = SOURCE_SETS[cls.source_set]
            numbers = {k: v for k, v in case_numbers(classes[name]["cases"]).items() if k in flavours}
            for flavour in flavours:
                count = sum(len((results.get(flavour) or {}).get((cls.jvm_name, m), [])) for m in cls.methods)
                if count:
                    numbers[flavour] = count
                elif results or flavour not in numbers:
                    without.append("NO CASE NUMBER %s %s%s" % (
                        name, flavour, ", the recorded number stays" if flavour in numbers else ""))
        classes[name]["cases"] = " ".join("%s=%d" % item for item in sorted(numbers.items())) or "-"

    lines, added = differences(old_specs, specs, old, classes)
    for line in lines + added + without:
        print(line)
    state.write_table("baseline.tsv", BASELINE_HEADER, specs)
    state.write_table("scenarios.tsv", SCENARIOS_HEADER, classes)
    print("Accepted: %d specification(s), %d test class(es), %d difference(s). Lowering, rewording or removing "
          "needs the maintainer." % (len(state.specs), len(classes), len(lines + added)))
    return 0


def read_runs(folder):
    """{server: {case: outcome}} of real runs, read as the integration environment reads them."""
    if not os.path.isdir(folder):
        raise UsageError("no folder %s" % folder)
    source = os.path.join(ROOT, "tools/api-compat/expected_results.py")
    spec = importlib.util.spec_from_file_location("expected_results", source)
    reader = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(reader)
    return {name: reader.observed(os.path.join(folder, name)) for name in sorted(os.listdir(folder))
            if os.path.isdir(os.path.join(folder, name, "junit"))}


def print_input(state, run, args, runs):
    print("Results read from %s" % os.path.abspath(args.results))
    for flavour in args.flavours:
        folder = "test%sDebugUnitTest" % flavour.capitalize()
        if run.results[flavour] is None:
            print("  %s: no folder %s" % (flavour, folder))
            continue
        named = {c.jvm_name for c in state.classes.values() if flavour in SOURCE_SETS.get(c.source_set, ())}
        print("  %s: %d result file(s), %d of %d named class(es) with a result"
              % (flavour, len(glob.glob(os.path.join(args.results, folder, "TEST-*.xml"))),
                 len(named & {classname for classname, _ in run.results[flavour]}), len(named)))
    if runs is None:
        print("Real servers: no run read (--servers)")
    else:
        print("Real servers read from %s: %s" % (os.path.abspath(args.servers), ", ".join(
            "%s %d case(s)" % (server, len(cases)) for server, cases in runs.items()) or "no run in it"))


def command_closure(root, args):
    state = State(root)
    if state.errors:
        return fail("Closure cannot be judged", state.errors)
    recorded = state.table("scenarios.tsv", SCENARIOS_HEADER, [])
    runs = read_runs(args.servers) if args.servers else None
    run = Evaluation(state, recorded, args.results, args.flavours, runs)
    print_input(state, run, args, runs)
    required = [s for _, s in sorted(state.specs.items()) if REQUIRED_FIRST in s.open]
    still_open, deviations, hidden = [], [], 0
    for identifier, spec in sorted(state.specs.items()):
        is_hidden = spec.state == HIDDEN
        if spec not in required and not is_hidden:
            continue
        if is_hidden:
            reasons = ["the status is not public; settled outside this check only"]
        else:
            reasons = ["coverage %s" % spec.coverage] if spec.coverage != "Adequate" else []
        reasons += ["gap: %s" % gap for gap in spec.gaps]
        reasons += [] if spec.names else ["no test"]
        reasons += ["revalidation pending"] if state.pending and identifier == RECORD_SPEC else []

        def named(cls, method):
            return any(c == cls and (not m or method is None or m == method) for c, m in spec.names)

        found = {}  # (class, why) -> (flavours, methods)
        for (cls, method), problems in run.problems.items():
            if named(cls, method):
                for why, flavours in problems.items():
                    entry = found.setdefault((cls, why), (set(), set()))
                    entry[0].update(flavours)
                    entry[1].update([method] if method and why != "no input" else [])
        for (cls, why), (flavours, methods) in sorted(found.items()):
            detail = [", ".join(sorted(flavours))] if flavours else []
            detail += [", ".join(sorted(methods))] if methods else []
            reasons.append("%s: %s (%s)" % (cls, why, "; ".join(detail)))
        if reasons:
            still_open.append("OPEN %s: %s" % (identifier, "; ".join(reasons)))
            hidden += is_hidden and spec not in required
        deviations += ["KNOWN DEVIATION %s: %s#%s (%s), not a pass" % (identifier, cls, method, ", ".join(flavours))
                       for (cls, method), flavours in sorted(run.deviations.items())
                       if named(cls, method) and not is_hidden]
    for line in still_open + deviations + [state.pending, state.unchanged]:
        if line:
            print(line)
    print("Closure: %d specification(s) need a test first, %d open%s."
          % (len(required), len(still_open) - hidden,
             "; %d more with a status that is not public" % hidden if hidden else ""))
    return 1 if still_open else 0


# --- Report against a commit

PROTECTION = re.compile(
    r"^(\.github/workflows/|app/build\.gradle$|settings\.gradle$|tools/ci/|tools/api-compat/expected-results/"
    r"|docs/testing/specifications/.*\.tsv$|app/lint-baseline\.xml$|docs/architecture/decisions/"
    r"|app/src/\w*[tT]est\w*/(resources/|assets/|.*/fixtures?/))")
TEST_SOURCE_RE = re.compile(r"^app/src/(%s)/.*\.(kt|java)$" % "|".join(SOURCE_SETS))
ASSERTION_RE = re.compile(r"(?<!fun )\b(?:assert\w*|fail|verify\w*|expectThrows)\s*[({<]")


def git(root, *arguments):
    done = subprocess.run(["git", "-C", root] + list(arguments), stdout=subprocess.PIPE, stderr=subprocess.PIPE)
    if done.returncode:
        raise UsageError("git %s: %s" % (arguments[0], done.stderr.decode("utf-8", "replace").strip()))
    return done.stdout.decode("utf-8", "replace")


def command_report(root, args):
    commit = git(root, "rev-parse", "--verify", args.commit + "^{commit}").strip()
    state = State(root)
    old_files, old_errors = {}, []
    for path in git(root, "ls-tree", "-r", "--name-only", commit, "--", SPEC_DIR).split("\n"):
        if FILE_RE.match(os.path.basename(path)):
            old_files[os.path.basename(path)] = git(root, "show", "%s:%s" % (commit, path))
    old_outside = {}
    old_specs = parse_specs(old_files, old_errors, old_outside)
    changed = {}  # path -> A, M or D, untracked files included
    fields = git(root, "diff", "--name-status", "--no-renames", "-z", commit).split("\0")
    for status, path in zip(fields[::2], fields[1::2]):
        changed[path] = status[0]
    for path in git(root, "ls-files", "--others", "--exclude-standard", "-z").split("\0"):
        if path:
            changed[path] = "A"

    out = ["Behavioural baseline: changes against %s" % commit[:12], "", "Specifications"]
    if old_specs:
        lines = differences(baseline_rows(old_specs, old_outside), baseline_rows(state.specs, state.outside), {}, {})[0]
        out += ["  " + line for line in lines] or ["  no change"]
    else:
        out.append("  none at that commit: all %d are new" % len(state.specs))
    if state.errors or old_errors:
        out.append("  problems while reading: %d now, %d at the commit (see `static`)"
                   % (len(state.errors), len(old_errors)))

    # Named classes, now or at the commit, and their base classes.
    wanted = set()
    queue = [cls for spec in list(old_specs.values()) + list(state.specs.values()) for cls, _ in spec.names]
    while queue:
        name = queue.pop()
        if name not in wanted:
            wanted.add(name)
            queue += [n for d in state.index.get(name, []) for n in d.supertypes]
    tests = []
    for path, status in sorted(changed.items()):
        if not TEST_SOURCE_RE.match(path):
            continue
        full = os.path.join(root, path)
        before = "" if status == "A" else code_only(git(root, "show", "%s:%s" % (commit, path)))
        after = code_only(read_text(full)) if os.path.isfile(full) else ""
        if set(re.findall(r"\b(?:class|interface|object)\s+(\w+)", before + "\n" + after)) & wanted:
            tests.append("  %s %s: %s -> %s" % (
                status, path, "-" if status == "A" else len(ASSERTION_RE.findall(before)),
                len(ASSERTION_RE.findall(after)) if os.path.isfile(full) else "deleted"))
    out += ["", "Changed test files with a named scenario (assertions before -> after)"] + (tests or ["  none"])
    protection = ["  %s %s" % (status, path) for path, status in sorted(changed.items()) if PROTECTION.match(path)]
    out += ["", "Changed files of the protection itself"] + (protection or ["  none"])
    print("\n".join(out + ["", "The number of assertions is a pointer, not a verdict."]))
    return 0


def flavour_list(value):
    flavours = tuple(f for f in value.split(",") if f)
    if not flavours or set(flavours) - set(FLAVOURS):
        raise argparse.ArgumentTypeError("a list of %s" % ", ".join(FLAVOURS))
    return flavours


def main(argv=None, root=ROOT):
    parser = argparse.ArgumentParser(description="The behavioural baseline check.")
    commands = parser.add_subparsers(dest="command", required=True)
    commands.add_parser("static")
    results = commands.add_parser("results")
    results.add_argument("--results", default=os.path.join(root, "app/build/test-results"))
    results.add_argument("--flavours", type=flavour_list, default=FLAVOURS)
    commands.add_parser("accept").add_argument("--results")
    closure = commands.add_parser("closure")
    closure.add_argument("--results", default=os.path.join(root, "app/build/test-results"))
    closure.add_argument("--flavours", type=flavour_list, default=FLAVOURS)
    closure.add_argument("--servers")
    commands.add_parser("report").add_argument("commit")
    args = parser.parse_args(argv)  # bad usage exits with 2
    try:
        return globals()["command_" + args.command](root, args)
    except UsageError as error:
        print("spec_baseline: %s" % error, file=sys.stderr)
        return 2


if __name__ == "__main__":
    sys.exit(main())
