# Behavioural specifications

What Cithara is expected to do, as the maintainer approved it (version 1, 2026-12-29, with the additions of 2026-12-31): 260 specifications with a Given, a When and a Then. Meeting them is required.

- A specification says what a user or a server can observe. The architecture decision (ADR) decides and says why: if the two differ, the ADR holds and the difference is reported.
- It is not a test, and not a claim that the app already does it. **State** says how far it does.

One file for each [decision record](../../architecture/decisions/README.md), `ADR-001.md` to `ADR-011.md`; the rest is in `other-decisions.md`. `baseline.tsv` and `scenarios.tsv` are written by the check.

## How to read a specification

| Row | Meaning |
| --- | --- |
| Rule | The invariants it makes observable, or the day the maintainer decided it; 2026-12-29, the approval of version 1, stands where no earlier date is on record |
| State | Whether the app does it: `Compliant`, `Partially compliant`, `Non-compliant`, `Not verified`, `Not applicable` |
| Coverage | How well tests protect it: `Adequate`, `Incomplete`, `Ineffective`, `Missing`, `Manual review required` |
| Open work | See below |
| Scenarios | The tests (`Class` or `Class#method`), `Review` for what only a review can check, and each named `Gap` |

**Given**, **When**, **Then**, **Postconditions** and **Failure and recovery** are the approved words. **Limits** says what the rule does not cover.

Open work:

- `correction planned`: the app does not do it yet, and the work is planned;
- `verification planned`: whether the app does it is not known yet, or an outside limitation applies, and the work is planned;
- `test required first`: the test must exist before the version of the HTTP client changes;
- `test planned`: only a test is missing, and it is planned;
- `none`.

A few security-relevant specifications show `Not settled` as State and as Coverage, with the open work `remaining work planned` (`test required first` may stand beside it). It says only that their state is not public. It is never a pass and settles nothing, no marked test of this repository names them, and a change from or to it is printed as `STATUS HIDDEN` or `STATUS SHOWN` and needs the maintainer.

## The check

[`tools/ci/spec_baseline.py`](../../../tools/ci/spec_baseline.py) needs only Python 3.

| Command | When | What it does |
| --- | --- | --- |
| `static` | In CI, before the tests | Format, rules of state and coverage, named tests exist, every ADR invariant has a specification or a gap, nothing differs from `baseline.tsv` and `scenarios.tsv` |
| `results` | In CI, after the tests: one job for each flavour, with `--flavours` | Every named scenario ran in each of its flavours, and how it ended |
| `accept` | By hand | Rewrites the two tables and prints every difference |
| `closure` | By hand | Lists the specifications marked `test required first` that are not settled, and why, and those that are `Not settled` |
| `report COMMIT` | By hand | What changed against a commit, also in the protection itself |

Only **passed** is a pass. Each of these is listed and counted on its own:

| Result | Meaning |
| --- | --- |
| Known deviation | The test asserts the approved behaviour and failed in the recorded way |
| Observation | The test records a value and asserts nothing |
| Revalidation pending | A new version is in use and its revalidation is open |
| Gap | No test |

A named test that fails, does not run or is skipped for another reason blocks.

`closure` takes `--results DIR` and `--flavours` like `results`, and `--servers DIR` with real runs, one folder for each server as `tools/api-compat/run-integration.sh` leaves them. It first says what it read. The expected results of the servers show no execution: without `--servers` their scenarios have `no input`. A server case is shown when it passed on one server and failed on none.

## The record of the HTTP client

[`http-client-validation.properties`](../../../app/src/test/resources/http-client/http-client-validation.properties) holds the versions of the HTTP client (BS-008-005). `static`, `results` and `closure` read it on every run, because Gradle reuses the result of an unchanged test. An urgent update may go on while its revalidation is pending, only if explicitly approved, with an owner, a reason and a fixed deadline of at most 30 days: it is printed as pending, never as a pass, and blocks when the entry is incomplete or the deadline has passed. Every change of the record is a difference that `accept` records. The check gives no authorization to release.

A test gets a known deviation or an observation from `@KnownDeviation` or `@Observation` with `SpecificationRule` (package `com.gesaracino.cithara.specification`), only for deterministic results.

## Who may change what

- Raising a State or a Coverage needs evidence: a test run or a record that shows it.
- Lowering one, rewording or removing a specification, or removing a named test needs the maintainer.
- `accept` records a change, also a lowered one. The reviewer reads its differences and `report`.

## Limits of the check

It detects, it does not prevent.

- A passing test with an empty or weakened body passes: no check reads an assertion.
- It cannot tell whether each point under **Then** is protected. `Adequate` is a judgement of the reviewer; the check sees an unprotected point only when a `Gap:` names it, not when **Limits** alone mentions it.
- Text, test and tables can be lowered in one commit.
- The steps of the workflow and the script itself can be edited.
- `results` blocks an observation or a known deviation on a specification that is `Compliant` or `Not applicable`, and one that its specification does not name. On another specification a named test can be marked only through `accept`: `scenarios.tsv` records each marker and its arguments, so one that appears, changes or goes is a difference in `static`, and `results` blocks one that is not recorded.
- A parameterized case that is replaced by another one keeps the number of cases.
- The sources are read with regular expressions, and a switched-off test is seen by `results` only.
- `correction planned` and `verification planned` are marks: this check does not prove what is behind them.
- Tests on real servers and devices are not run by this check. For servers it reads the committed expected results, for devices it sees only that the test method exists.
- Some checks of planned work are kept outside this repository until their correction, and CI does not run them.
