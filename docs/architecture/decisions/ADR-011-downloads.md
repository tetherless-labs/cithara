# ADR-011: Downloads work without internet and belong to their server

| | |
| --- | --- |
| **Status** | Accepted on 2026-12-23 |
| **Decided** | 2026-12-14 (podcast episodes in the Downloads list), 2026-12-23 (tracks and episodes kept apart). For the network rule and for what keeps a download, no decision date was recorded |
| **Related** | [ADR-001](ADR-001-offline-first.md), [ADR-004](ADR-004-server-and-account-isolation.md) |
| **Compliance** | [Coverage and gaps](../../testing/REGRESSION_COVERAGE.md#adr-011) |

## Context

Android and Media3 can hold back a download until the network is "validated", which means that the internet was reached. A home network without internet never gets there, although the music server is on it. A download can also stop halfway, or get an error answer instead of music.

## Decision

The app decides itself when a download may run. A download that fails for a passing reason stays in the list and is tried again, with a limit.

## Invariants

| Id | Rule | Why |
| --- | --- | --- |
| **011-1** | A download must not be blocked solely because Internet connectivity is unavailable when the target music server is reachable. All other applicable download policies and user preferences remain in effect. | The server may be in the same house |
| **011-2** | A failed connection or a sign-in problem keeps the download. Only a conclusive answer, such as "not found", ends it. An error answer is never stored as audio or as a cover | The user should not have to choose the songs again |
| **011-3** | A download belongs to the server and the account it came from, and is shown and played only for them | Two servers can use the same id for different songs, and two accounts can have different rights |
| **011-4** | A podcast episode never stands in for a song in albums, genres, years or search. The Downloads list is the exception: it shows both | An episode is not a track of an album |

## Not invariants

| Kind | Item |
| --- | --- |
| Design decision | The user's choice "only on Wi-Fi" still holds back downloads |
| Mechanism | How downloads are held back and released, the number of retries, and where files are stored ([Offline-first architecture](../OFFLINE_FIRST.md) §8.2) |
| Mechanism | Deleting a server deletes its downloads, after a question to the user |
| Limitation | Downloads to a folder the user chose recover less well, and are found by artist, title and album instead of by server |
| Deferred | How the app treats the downloads it kept after a server's address or username was changed. 011-3 holds; the behaviour that meets it is not decided ([ADR-004](ADR-004-server-and-account-isolation.md)). Nothing here approves deleting existing downloads automatically |

## Rejected alternatives

| Alternative | Reason |
| --- | --- |
| Use Android's or Media3's network condition for downloads that may run | A home network without internet never meets it |

## Where it applies

Downloads in the app's storage. Downloads to a chosen folder follow 011-1 and 011-4; the others only in part.
