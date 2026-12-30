# ADR-002: A change is saved with an outbox entry, then sent

| | |
| --- | --- |
| **Status** | Accepted on 2026-12-23 |
| **Decided** | 2026-12-17 (outbox principles), 2026-12-19 (claim, send, commit), 2026-12-23 (direct operations; one owner for each kind of change), 2026-12-29 (a direct request is sent once; background delivery starts no download) |
| **Related** | [ADR-003](ADR-003-outcomes-and-answers.md) (what an answer means), [ADR-004](ADR-004-server-and-account-isolation.md) |
| **Compliance** | [Coverage and gaps](../../testing/REGRESSION_COVERAGE.md#adr-002) |

## Context

A user likes a song without a connection, or while the server is slow to answer something else. The change must show at once, survive a restart and reach the server later, once.

## Decision

A change that must reach the server is saved together with an **outbox entry**: a saved note that says what still has to be sent. The outbox delivers it later in three steps.

```mermaid
flowchart LR
    U["User changes something"] --> S["Save the change and<br/>its outbox entry<br/>(one transaction)"]
    S --> V["Shown at once"]
    S --> C["Claim<br/>(short, locked)"] --> N["Send<br/>(no lock)"] --> K["Commit the answer<br/>(short, locked)"]
```

Not everything goes through the outbox:

| Kind of operation | Examples | Path | If it fails |
| --- | --- | --- | --- |
| Durable user change | Likes, ratings, playlists, edits of shares, podcasts, radio stations, plays, resume positions, the play queue | Outbox | Kept and sent later |
| Immediate command | Create a share link, start a library scan, ask the server to download an episode | Sent directly | The user is told and can try again |
| Notification that is soon out of date | "Now playing" | Sent directly | Dropped |

A command is not queued because the user needs its result now; run hours later, it would be a surprise.

## Invariants

| Id | Rule | Why |
| --- | --- | --- |
| **002-1** | A queued change and its outbox entry are saved atomically: both in the same local transaction, or neither. This happens before any request. The change is shown at once and does not wait for the network | Nothing is lost, and nothing is half saved, whatever happens next |
| **002-2** | No request runs while a lock or transaction is held that a local save needs | Otherwise a slow server freezes the user's next tap |
| **002-3** | An answer is applied only to the exact version of the change that was sent | It must not confirm something the server never saw |
| **002-4** | When the user edits a change while it is being sent, the latest intent wins and nothing is lost | The user's last action counts |
| **002-5** | Each kind of change has exactly one owner that sends and retries it, with a limit. No screen and no second mechanism does it too | Two owners cause duplicates and endless traffic |
| **002-6** | Waiting changes survive a restart, the end of the app's process and a lost connection | Android can end the app at any time |
| **002-7** | Changes to the same item are sent in the order in which they were made | The server ends in the state the user chose |
| **002-8** | A direct operation deals with its own failure: a command tells the user, a notification may be dropped. After an unknown outcome it is not repeated blindly if repeating it could act twice | Being outside the outbox is no excuse for silence or duplicates |

## Not invariants

| Kind | Item |
| --- | --- |
| Design decision | Claim, send and commit inside the existing outbox |
| Design decision | An edit of the play queue writes the saved queue and, when due, its outbox entry in one transaction. It is due while "Sync play queue" is on, the queue is not empty, and a queue was exchanged with the server before or a change already waits. Only sending is delayed, until a series of edits ends |
| Design decision | Every request of a delivery uses the server address and account captured at the claim |
| Design decision | When a play queue or a radio edit was replaced while it was sent, the confirmed older version becomes the starting point of the newer one |
| Design decision | The app sends a direct request once. Its HTTP client does not repeat it by itself either (002-8). What a proxy on the way does is outside the app's control |
| Design decision | Background work that delivers a like starts no download. If the app is set to download liked albums or artists, the download of one whose like was delivered while the app was closed starts when the app is next opened |
| Mechanism | The number of delivery loops (likes and playlists have their own today), retry counts and waiting times, background jobs, table layout |
| Limitation | A refused or unresolved change holds back later changes to the same item until the user decides |
| Limitation | A direct operation is also tried without a connection, and fails then |
| Limitation | A resume position gets its outbox entry in a second step, which does not meet 002-1 yet. It is saved first in the app's preferences; the app repeats the second step at the next save or start. Checked on 2026-12-23 on an emulator, with a real end of the process between the two steps: the position was queued and sent once at the next start |
| Limitation | With "Sync play queue" off, or before the first exchange of a play queue with the server, an edit of the queue writes no entry. Before that exchange, the first save during playback writes the first one, and it can replace the queue the server holds |

## Rejected alternatives

| Alternative | Reason |
| --- | --- |
| Hold the lock during the request (the design until 2026-12-19) | Every local save waited for the server's answer |
| A second synchronization engine or a general conflict framework | More complexity than the problem needs; the existing outbox is enough |

## Where it applies

Every change listed above. **Not:** data that lives only on the phone, such as pins, local radio stations and settings. Details and the behaviour of each operation: [Offline-first architecture](../OFFLINE_FIRST.md) §7.
