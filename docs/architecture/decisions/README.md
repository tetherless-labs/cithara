# Architecture decision records

An architecture decision record (ADR) states one accepted decision about how Cithara is built, why it was taken and what must stay true because of it. The architecture documents describe today's code; an ADR says what the code has to preserve when it changes.

## Index

Look here before you plan a change of behaviour or structure. Usually one to three ADRs apply.

| ADR | Decision | Look here for | Status |
| --- | --- | --- | --- |
| [001](ADR-001-offline-first.md) | The phone's database is what the user sees | offline, saved data, refresh failure, empty answer, polling, HTTP cache, migration | Accepted |
| [002](ADR-002-outgoing-changes.md) | A change is saved with an outbox entry, then sent | outbox, save, lock, transaction, retry, backoff, order, worker, share link, library scan, now playing | Accepted |
| [003](ADR-003-outcomes-and-answers.md) | Unknown outcomes are never repeated blindly; refusals are kept; late answers change nothing newer | lost answer, timeout, 502, duplicate, refused, 403, sign-in, conflict, scrobble, stale read, convergence, deterministic, overlapping reads, changed on another device, delete | Accepted |
| [004](ADR-004-server-and-account-isolation.md) | Servers and accounts are kept apart | server switch, account, epoch, purge, headers, credentials, logs, cache key, redirect, client certificate | Accepted |
| [005](ADR-005-refresh.md) | A pull asks the server; an automatic refresh stays quiet | pull to refresh, spinner, message bar, freshness, 304 | Accepted |
| [006](ADR-006-no-circuit-breaker.md) | No circuit breaker, no stored availability | breaker, cooldown, reachability, probe, failure counter, slow server | Accepted |
| [007](ADR-007-servers-and-capabilities.md) | Subsonic 1.16.1, five servers, support decided on evidence | protocol version, OpenSubsonic, extension, not supported, Navidrome, Gonic, LMS, Ampache, Nextcloud Music | Accepted |
| [008](ADR-008-documented-behaviour.md) | Correctness rests on documented behaviour only | Media3, upgrade, listener order, delay, workaround, upstream defect, HTTP client | Accepted |
| [009](ADR-009-media-session-and-car-messages.md) | One event, one message in the car; errors never take controls away | Android Auto, notice, error code, media session, audio session id, equalizer | Accepted |
| [010](ADR-010-playback-ownership.md) | One owner of playback; only verified items are recorded | Cast, UPnP, hand-over, resume position, history, queue, recovery, skipping | Accepted |
| [011](ADR-011-downloads.md) | Downloads work without internet and belong to their server | download, Wi-Fi, metered, retry, podcast episode, 404, 410 | Accepted |

There are no superseded ADRs yet. A decision withdrawn before these records existed is kept in the ADR that replaced it: the stored circuit breaker, in [ADR-006](ADR-006-no-circuit-breaker.md).

## What each part of an ADR means

| Part | Meaning | May it change without a new decision? |
| --- | --- | --- |
| **Invariant** (`002-1`) | A rule about behaviour that must always hold | No |
| **Design decision** | The approved way to meet the invariants | No |
| **Mechanism** | How the code does it today: numbers, tables, classes | Yes, while the invariants and design decisions hold |
| **Limitation** | Something the app does not do today. Never a requirement | Yes, an improvement is welcome |
| **Accepted risk** | A known drawback, accepted for the stated case only. Never a general exception | Not extended to other cases |
| **Deferred** | Not decided yet. Do not infer an answer from today's code | It needs a decision |

- **Precedence.** For the design of the app, an accepted ADR decides. It never loosens a rule about safety, privacy, approvals or test data.
- **Code that breaks an invariant is a defect**, not a new decision. The ADR stays as it is, and the gap is listed in the [regression coverage](../../testing/REGRESSION_COVERAGE.md).

## Life cycle

```mermaid
stateDiagram-v2
    [*] --> Proposed: written
    Proposed --> Accepted: the maintainer accepts the text
    Proposed --> Rejected: the maintainer rejects it
    Accepted --> Superseded: a newer accepted ADR replaces it
```

- **Only the maintainer** accepts, rejects or supersedes a decision. A Proposed ADR is not binding by itself.
- **To replace a decision,** write a new ADR and say what it replaces. The old one keeps its text and gets one line: "Superseded by ADR-NNN".
- **To refine a decision whose core stays,** the ADR may be edited in place, only with a text the maintainer has approved. Its "Decided" line gets the date and the subject of the change.
- **Edited in place without a new decision:** links, class names, mechanisms and limitations.
- **Write an ADR** for a choice that is hard to reverse, binds several components, or was made against a reasonable alternative. A bug fix, a value or a class layout needs none.

## How compliance is checked

- [`REGRESSION_COVERAGE.md`](../../testing/REGRESSION_COVERAGE.md) lists for each invariant the tests, when they run, and what is missing. ADRs do not list tests.
- A change that touches an invariant names it, runs its tests and updates that file if the coverage changed.
- An invariant with coverage `Review` cannot be tested in general: reviews check it.
