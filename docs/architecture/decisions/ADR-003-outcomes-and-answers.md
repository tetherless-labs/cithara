# ADR-003: Unknown outcomes, refusals and late answers

| | |
| --- | --- |
| **Status** | Accepted on 2026-12-23 |
| **Decided** | 2026-12-16 to 2026-12-20 (the general rules), 2026-12-23 (play reports; playlist creation after a gateway error), 2026-12-25 (radio: HTTP 403 and error 60). A temporary rule of 2026-12-03 for play reports ended on 2026-12-23 |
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
| Unknown | The connection broke after sending | Idempotent: sent again. Not idempotent: not repeated blindly (003-1) |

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
| Design decision | **Play reports:** a report whose delivery outcome is unknown is never repeated automatically, also after a restart. A report that was demonstrably not sent, or not handled, is kept and sent later. Delivery is not promised to happen exactly once |
| Design decision | **New playlist:** a 502, 503 or 504 without a Subsonic answer, and a 303, are unknown outcomes. The app does not send the creation again; the user decides. A playlist with the same name does not prove that it is the one |
| Design decision | **Radio, HTTP 403 and Subsonic error 60:** a specific, documented Subsonic error code takes precedence over the HTTP status. Error 60, and a 403 without such a code, are conclusive refusals, as for every other change. One exception: when such a 403 answers the request, already sent, to create a new station, the outcome is unknown. The app does not send the creation again by itself and does not offer "Keep on this device"; the user decides |
| Mechanism | Before a play report the app sends `ping`, so that a server that is down costs no play. The `ping` is not a requirement and does not promise that the report arrives |
| Mechanism | Which status and error code belongs to which outcome ([API client](../API_CLIENT_ARCHITECTURE.md) §7 to §9) |
| Ended | The temporary exception that 003-1 mentions, one repeat of a play report, ended on 2026-12-23. No exception to 003-1 is in force |
| Limitation | A play can be missing on the server: a report whose outcome is unknown is not repeated, even if it never arrived |
| Limitation | After an app update, a play or a new playlist that an older version left waiting, with no saved reason, can be sent once more. The play can then be counted twice, the playlist created twice |
| Limitation | Adding a podcast channel that is answered with a 303, or a 503 without a Subsonic answer, is still sent again. It is a possible defect, not confirmed ([RC-01](../../testing/REGRESSION_COVERAGE.md#gaps)) |
| Accepted risk | A share link whose answer is lost can exist on the server without the app knowing it |
| Accepted risk | Album and artist lists keep the heart saved on the phone. A heart changed on another device shows up later |

## Rejected alternatives

| Alternative | Reason |
| --- | --- |
| Treat HTTP 502 and 504 as "not done" when something is created | A gateway sends them also after the server has done the work (podcast channels, 2026-12-20) |
| Promise that each change is applied exactly once | The protocol gives no means to prove it |

## Where it applies

Every operation of [ADR-002](ADR-002-outgoing-changes.md), direct ones included. Details for each operation: [Offline-first architecture](../OFFLINE_FIRST.md) §7.5 to §7.7.
