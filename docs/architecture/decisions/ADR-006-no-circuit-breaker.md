# ADR-006: No circuit breaker, no stored availability

| | |
| --- | --- |
| **Status** | Accepted on 2026-12-23 |
| **Decided** | 2026-12-17 (circuit breaker withdrawn), 2026-12-23 (limits of the reachability check), 2026-12-29 (a check that runs out of time; an attempt already scheduled, at most eight checks) |
| **Replaces** | The stored circuit breaker for radio, approved and withdrawn on 2026-12-17 |
| **Related** | [ADR-001](ADR-001-offline-first.md), [ADR-005](ADR-005-refresh.md), [ADR-007](ADR-007-servers-and-capabilities.md) |
| **Compliance** | [Coverage and gaps](../../testing/REGRESSION_COVERAGE.md#adr-006) |

## Context

A **circuit breaker** counts failures and then stops asking for a while. A development version of Cithara had one, for servers whose radio list kept failing. It stored failures and waiting times next to the outbox, which already retries with limits. The maintainer then decided to remove it.

## Decision

An earlier failure never stops a request the user asks for. Saved data covers the time without a server, and the outbox alone decides when a waiting change is tried again.

The app does keep one small memory: whether the active server answered last time. It helps to show saved data at once instead of waiting. It must stay within the limits of 006-2.

## Invariants

| Id | Rule | Why |
| --- | --- | --- |
| **006-1** | No circuit breaker and no equivalent under another name: failed requests never leave a stored state that holds back later requests to a server or a feature | One unclear answer would hide a feature that works |
| **006-2** | The reachability check is limited to this: <ul><li>it lives in memory only;</li><li>it changes only on evidence from real requests;</li><li>it keeps no lasting count of failures and no growing waiting time;</li><li>it never asks at intervals;</li><li>it never decides that a feature is not supported;</li><li>it never prevents a refresh the user asks for.</li></ul> | Beyond these limits it would be a circuit breaker |

A new mechanism of this kind needs the maintainer's explicit approval and a new ADR.

## Not invariants

| Kind | Item |
| --- | --- |
| Design decision | While the server is marked as not reachable, automatic work waits, and any answer from the server ends that state |
| Design decision | A reachability check that only runs out of time is no evidence: the state stays as it was. Only a connection problem marks the server as not reachable. This holds for every check, also the one after an interrupted request |
| Design decision | A bounded exception to "automatic work waits": an attempt that the outbox scheduled while the app was online can come due after the app has gone offline. The app then asks the server once whether it is there. Without an answer it sends no change, counts the attempt and schedules the next. **For one change this ends after at most eight checks;** then the change waits for an event, such as a new connection (001-4). The limit of eight is part of this decision. It extends to no other automatic work |
| Limitation | A server that accepts connections but never answers is therefore not shown as offline |
| Mechanism | Which failures count as a connection problem; the single check after an interrupted request; the short fixed pause between automatic refreshes of the same list after a failure, which a pull ignores |
| Mechanism | The outbox's growing waiting time between attempts for one change. It belongs to that change and does not hold back others |

## Rejected alternatives

| Alternative | Reason |
| --- | --- |
| Stored circuit breaker for each operation (approved and withdrawn on 2026-12-17) | More stored state and a second retry policy, for a case that saved data and the outbox already cover |
| Stop using a feature for some days after a failed answer | A single unclear answer is no proof ([ADR-007](ADR-007-servers-and-capabilities.md)) |

## Where it applies

All requests to the music server. Details: [Offline-first architecture](../OFFLINE_FIRST.md) §5.
