# ADR-010: One owner of playback; only verified items are recorded

| | |
| --- | --- |
| **Status** | Accepted on 2026-12-23 |
| **Decided** | 2026-12-15 (missing song), 2026-12-20 (current player), 2026-12-23 (verified items, queue ownership, limited recovery) |
| **Related** | [ADR-004](ADR-004-server-and-account-isolation.md), [ADR-011](ADR-011-downloads.md) |
| **Compliance** | [Coverage and gaps](../../testing/REGRESSION_COVERAGE.md#adr-010). Cast is tested with a simulated receiver only |

## Context

Music can play on the phone, on a Cast device or on a UPnP renderer, and move between them. A Cast device keeps its queue when the app closes, when the account changes, and when another phone sends to it. Late reports from a player that was left, or from another person's queue, must not end up in this user's history.

## Decision

Two questions are kept apart:

| Question | Answer |
| --- | --- |
| **What is playing?** | An active Cast queue may decide it, also when the app starts. The app does not interrupt it |
| **What is saved or reported?** | Only what the app can verify: the item belongs to the server and account in use, and comes from the current player |

## Invariants

| Id | Rule | Why |
| --- | --- | --- |
| **010-1** | Only the player that is in use saves positions and completes items | A player that was left still reports old positions |
| **010-2** | Listening to an item once gives one play and one history entry. A finished item stays finished until it is played again | Double or returning entries make the history useless |
| **010-3** | The identity of an item, its server and its account are verified before anything about it is recorded or synchronized. An item that is not verified can play, but nothing is recorded or reported for it. An unverified or foreign queue never replaces the account's saved queue, bookmarks, positions, history or play counts | It may belong to someone else ([ADR-004](ADR-004-server-and-account-isolation.md)) |
| **010-4** | Offline, a song that is not on the phone stops playback. Queue and position stay, and no song is skipped | The user should notice, and keep their place |
| **010-5** | Automatic recovery after an interruption has a limit. After it nothing starts by itself, even when the network returns; the user presses Play | Music that starts by itself an hour later is a nuisance |

## Not invariants

| Kind | Item |
| --- | --- |
| Design decision | A change of server or account does not disconnect Cast |
| Design decision | What travels with an item so that it can be verified later contains no credentials and no readable server address or account name |
| Design decision | Verification relies on documented behaviour only ([ADR-008](ADR-008-documented-behaviour.md)). If the data is missing or changed, the item counts as not verified |
| Mechanism | Which fields an item carries to a Cast device (today its type, id, duration and a check value), how the check value is built, the name given to each hand-over, the number of retries and the seconds of waiting ([Offline-first architecture](../OFFLINE_FIRST.md) §8.1). Another implementation may replace them if every invariant and design decision still holds |
| Mechanism | When Cast ends, queue entries that the receiver did not describe are left out. The phone's saved queue then returns around the current song, if that song is verified for the account in use, is in the saved queue and the queue was not changed meanwhile. Otherwise the known part stays. Tested with a simulated receiver only |
| Limitation | After "Undo", the saved queue can still contain song ids of the account used before in one known case: an earlier version had saved them, and they stay until the queue is replaced. Accepted for this case only. Other known limits after a change of account: [Offline-first architecture](../OFFLINE_FIRST.md) §8.1 |
| Limitation | Cast, UPnP and the remote control over the local network have no recovery after a failure |
| Limitation | After an abrupt loss of the Cast connection, the phone may continue at the start of the song |
| Deferred | Whether a simpler design is possible, after a check on real Cast devices |

## Rejected alternatives

| Alternative | Reason |
| --- | --- |
| Skip to the next stored song when one is missing | Withdrawn in favour of a clear stop. The reason was not recorded |
| Tell old reports from new ones by the order in which they arrive | Media3 does not document that order ([ADR-008](ADR-008-documented-behaviour.md)) |

## Where it applies

010-1 to 010-3: phone, Cast and UPnP. 010-4 and 010-5: the phone's own player only.
