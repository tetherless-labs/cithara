# ADR-008: Correctness rests on documented behaviour only

| | |
| --- | --- |
| **Status** | Accepted on 2026-12-23 |
| **Decided** | 2026-12-15 (principle; upstream defects), 2026-12-18 (Media3 upgrades), 2026-12-29 (HTTP client: a lasting check; client certificates through its documented public APIs) |
| **Related** | [ADR-007](ADR-007-servers-and-capabilities.md), [ADR-009](ADR-009-media-session-and-car-messages.md) |
| **Compliance** | **Known deviations:** [coverage and gaps](../../testing/REGRESSION_COVERAGE.md#adr-008) |

## Context

Android, Media3, the libraries and the music servers all do things that nobody promised. Code that depends on them works until the next update, and then fails in ways that are hard to find.

## Decision

The app relies only on behaviour that the platform, the library or the protocol documents officially. A public method is not enough: what counts is whether the behaviour is documented.

**Never a basis for correct behaviour:**
- the order in which events or listeners are called, unless it is documented;
- a delay or an extra step on another thread that is meant to influence when an event arrives;
- internal details of a library, and behaviour that only happens to be so;
- a test or experiment that showed it once.

Reading library code and running experiments is welcome to investigate, explain and test. The result is called "observed", never "guaranteed".

## Invariants

| Id | Rule | Why |
| --- | --- | --- |
| **008-1** | The app is correct without relying on undocumented behaviour. If a requirement cannot be met that way, the conflict is reported and a different design or requirement is proposed. A workaround needs the maintainer's explicit approval | An update must not break the app silently |
| **008-2** | A known defect of a library is kept away from the app's logic, described, and stays visible in a test that reports it where it can be triggered | A hidden defect is forgotten, and its fix goes unnoticed |
| **008-3** | A Media3 upgrade is a separate piece of work, uses a stable release, and is finished only after the revalidation | The app uses Media3 parts that may change without notice |
| **008-4** | Every change of the HTTP client's version, made on purpose or brought in by another library, is noticed by a check. It then stands in one of two states that never mix: *validated*, or *revalidation pending*. Pending is never a pass | The version can change without anyone choosing it, and behaviour that the app relies on can change with it |

### 008-4 in detail

The HTTP client is OkHttp, Okio, Retrofit and the Media3 data source that uses OkHttp. The check compares a record in the repository with the versions the project declares **and** with those that are really in use.

| Situation | The build | The revalidation |
| --- | --- | --- |
| The versions are those of the record | Goes on | As recorded |
| A version changed and nobody recorded it | **Stops.** The message names each library with both versions, and what has to be tested again | None |
| **Revalidation pending:** the maintainer's explicit approval, and a record that names the new versions, the reason, an owner and a fixed deadline of at most 30 calendar days | Goes on, so an urgent security update is not held back | **Open.** Every run shows it, with owner and deadline, and never counts it as passed |
| The deadline has passed | **Stops**, also when the build reuses earlier test results | Open |
| **Validated:** the recorded behaviours were tested on the new versions, and the record names the evidence | Goes on | Passed |

- **Pending is not a waiver,** and it is never validated. It ends in two ways only: with the evidence, or with the return to the validated versions. Nothing extends a deadline by itself; a new one is a visible change of the record that the maintainer approves.
- The pending state itself authorizes no release: the maintainer decides a release apart from it, and the release names the open revalidation. No work that needs a passed revalidation is closed meanwhile.
- The first record, of 2026-12-29, only names the versions in use. It shows no revalidation.

## Not invariants

| Kind | Item |
| --- | --- |
| Mechanism | The Media3 contract tests, their report in CI, and the [revalidation steps](../ANDROID_AUTO_MESSAGES.md#8-media3-upgrades) |
| Accepted risk | Three known Media3 defects are documented and have no workaround ([list](../ANDROID_AUTO_MESSAGES.md#8-media3-upgrades)) |
| Limitation | On the phone, the app downloads podcast episodes with the `download` operation, which Subsonic documents for songs. LMS refuses it. This is a known deviation from 008-1, not an exception |
| Limitation | Some other uses of libraries do not meet 008-1 yet. They are known deviations, not exceptions, and their correction is planned ([coverage and gaps](../../testing/REGRESSION_COVERAGE.md#adr-008)) |

## Rejected alternatives

| Alternative | Reason |
| --- | --- |
| Accept what works in tests on today's versions | An observation is not a promise |

## Where it applies

All code, and every dependency upgrade.
