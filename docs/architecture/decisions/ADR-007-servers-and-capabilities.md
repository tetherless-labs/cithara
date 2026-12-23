# ADR-007: Subsonic 1.16.1, five servers, support decided on evidence

| | |
| --- | --- |
| **Status** | Accepted on 2026-12-23 |
| **Decided** | 2026-12-16 (five servers, one place for server rules), 2026-12-17 (support decided on evidence), 2026-12-18 (1.16.1 only) |
| **Related** | [ADR-006](ADR-006-no-circuit-breaker.md), [ADR-008](ADR-008-documented-behaviour.md) |
| **Compliance** | **Met for radio, partly elsewhere:** [coverage and gaps](../../testing/REGRESSION_COVERAGE.md#adr-007) |

## Context

Servers differ: some lack a feature, some add one, some have defects. If the app confuses "not supported" with "did not work just now", the user loses a feature for no reason.

## Decision

Cithara speaks the Subsonic REST API 1.16.1 and officially supports five servers: **Navidrome, Gonic, LMS (Lightweight Music Server), Ampache and Nextcloud Music.** It keeps four things apart:

| | Example | Handling |
| --- | --- | --- |
| Protocol requirement | `getAlbumList2` | Used on every server |
| Optional OpenSubsonic extension | Lyrics by song id | Only when the server declares it |
| Server limitation | A server that ignores a parameter | A rule with evidence, in one place |
| Account permission | "Not authorized" | A refusal for this user, not a missing feature |

## Invariants

| Id | Rule | Why |
| --- | --- | --- |
| **007-1** | The app uses the documented operations of Subsonic 1.16.1. There is no code, test or negotiation for older versions; an older server is not turned away either | One target to test |
| **007-2** | An OpenSubsonic extension is used only when the server declares it, and the app works without it | Many servers have none |
| **007-3** | An operation is supported, not supported or unknown. "Not supported" needs conclusive evidence: the protocol version or the server's own documentation. A failed or unclear answer means "unknown" | A proxy error looks like a missing feature |
| **007-4** | Behaviour that depends on the server type is defined in one place, with its evidence | Otherwise nobody can say what the app does for a server |
| **007-5** | Every change keeps working with all five servers | It is what the project promises |

Changing the list of servers or the protocol version needs the maintainer's explicit approval.

## Not invariants

| Kind | Item |
| --- | --- |
| Mechanism | The class that holds the server rules, the recorded answers used as test data, and the tested server versions |
| Limitation | Defects of single servers that the app cannot repair: [`docs/api/upstream-issues/`](../../api/upstream-issues/README.md) |

## Rejected alternatives

| Alternative | Reason |
| --- | --- |
| Support for 1.16.0 and earlier | Not required (2026-12-18); no further reason was recorded |
| One failed answer marks a feature as unsupported | One unclear answer switched a feature off for days |

## Where it applies

All requests to the music server. Details: [API client](../API_CLIENT_ARCHITECTURE.md) §8.
