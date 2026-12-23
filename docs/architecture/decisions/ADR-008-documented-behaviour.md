# ADR-008: Correctness rests on documented behaviour only

| | |
| --- | --- |
| **Status** | Accepted on 2026-12-23 |
| **Decided** | 2026-12-15 (principle; upstream defects), 2026-12-18 (Media3 upgrades) |
| **Related** | [ADR-007](ADR-007-servers-and-capabilities.md), [ADR-009](ADR-009-media-session-and-car-messages.md) |
| **Compliance** | **Known deviation:** [coverage and gaps](../../testing/REGRESSION_COVERAGE.md#adr-008) |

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

## Not invariants

| Kind | Item |
| --- | --- |
| Mechanism | The Media3 contract tests, their report in CI, and the [revalidation steps](../ANDROID_AUTO_MESSAGES.md#8-media3-upgrades) |
| Accepted risk | Three known Media3 defects are documented and have no workaround ([list](../ANDROID_AUTO_MESSAGES.md#8-media3-upgrades)) |
| Limitation | On the phone, the app downloads podcast episodes with the `download` operation, which Subsonic documents for songs. LMS refuses it. This is a known deviation from 008-1, not an exception |

## Rejected alternatives

| Alternative | Reason |
| --- | --- |
| Accept what works in tests on today's versions | An observation is not a promise |

## Where it applies

All code, and every dependency upgrade.
