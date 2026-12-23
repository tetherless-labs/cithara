# ADR-003: Unknown outcomes, refusals and late answers

| | |
| --- | --- |
| **Status** | Accepted on 2026-12-23 |
| **Decided** | 2026-12-03 (repeated play report), 2026-12-16 to 2026-12-20 (the other rules) |
| **Related** | [ADR-002](ADR-002-outgoing-changes.md), [ADR-007](ADR-007-servers-and-capabilities.md) |
| **Compliance** | [Coverage and gaps](../../testing/REGRESSION_COVERAGE.md#adr-003) |

## Context

A server can carry out a request although its answer is lost. Subsonic has no way to mark a repeated request as "the same one", so some repeats act twice: a second playlist, a second play. Such a request is called **not idempotent**; setting a rating twice is idempotent.

## Decision

Each answer leads to one of four reactions.

| Outcome | Example | Reaction |
| --- | --- | --- |
| Done | A valid `ok` answer | The change is finished |
| Conclusive refusal | Not allowed | Kept, shown, no automatic repeat |
| Temporary failure, or sign-in needed | No connection; an expired password | Kept, and sent again later or after sign-in |
| Unknown | The connection broke after sending | Idempotent: sent again. Not idempotent: the server is asked first |

## Invariants

| Id | Rule | Why |
| --- | --- | --- |
| **003-1** | A write that is not idempotent and has an unknown outcome is never repeated blindly. The app checks the server where it can, otherwise the user decides. One temporary exception, for play reports, is named below | A duplicate is worse than a question |
| **003-2** | A conclusive refusal is stored and shown, and the user can retry or discard it. It is not repeated automatically | The user learns that something needs attention, and the server is not asked forever |
| **003-3** | A temporary failure never becomes a refusal, however often it happens. A sign-in problem is neither | Otherwise a bad connection or an old password would cost the user a change |
| **003-4** | A late answer never overwrites a newer or waiting change, never brings back a deleted item, and a confirmed change is never applied twice | Old data must not undo what the user just did |
| **003-5** | The same saved state and the same answer always lead to the same result. Once changes can be sent and open conflicts are resolved, the phone and the server end in the same state | A result that depends on chance cannot be tested or explained |

## Not invariants

| Kind | Item |
| --- | --- |
| Design decision | "Keep on this device" is offered for a new radio station only if no attempt can have created it on the server |
| Design decision | A rating read from the server is compared by a counter of confirmed changes, not by the clock |
| Mechanism | Which status and error code belongs to which outcome ([API client](../API_CLIENT_ARCHITECTURE.md) §7 to §9) |
| Accepted risk | **Play reports only, a temporary exception to 003-1:** a play whose outcome is unknown, because the connection broke or no answer came in time, is sent once more, at most once, with its original time. It can be counted twice. This is no model for any other write that is not idempotent, and it holds only until the lasting rule is decided |
| Limitation | After a gateway error (502, 504) a play report or a new playlist may be sent again more often than these rules allow. This is **not** part of the exception above. It is a possible defect, not confirmed yet ([RC-01](../../testing/REGRESSION_COVERAGE.md#gaps)) |
| Accepted risk | A share link whose answer is lost can exist on the server without the app knowing it |
| Accepted risk | Album and artist lists keep the heart saved on the phone. A heart changed on another device shows up later |
| Deferred | The lasting rule for play reports. The preference so far: rather lose a play than count it more than once |
| Deferred | How radio treats HTTP 403 and Subsonic error 60. Other features treat both as a refusal; radio does not follow from that |

## Rejected alternatives

| Alternative | Reason |
| --- | --- |
| Treat HTTP 502 and 504 as "not done" when something is created | A gateway sends them also after the server has done the work (podcast channels, 2026-12-20) |
| Promise that each change is applied exactly once | The protocol gives no means to prove it |

## Where it applies

Every operation of [ADR-002](ADR-002-outgoing-changes.md), direct ones included. Details for each operation: [Offline-first architecture](../OFFLINE_FIRST.md) §7.5 to §7.7.
