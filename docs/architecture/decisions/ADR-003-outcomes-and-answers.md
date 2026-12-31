# ADR-003: Unknown outcomes, refusals and late answers

| | |
| --- | --- |
| **Status** | Accepted on 2026-12-23 |
| **Decided** | 2026-12-16 to 2026-12-20 (the general rules), 2026-12-23 (play reports; playlist creation after a gateway error), 2026-12-25 (radio: HTTP 403 and error 60), 2026-12-29 (reads that overlap; something changed on another device; other 4xx answers), 2026-12-31 (two exceptions for a playlist's name; a visibility that the server does not state). A temporary rule of 2026-12-03 for play reports ended on 2026-12-23 |
| **Related** | [ADR-002](ADR-002-outgoing-changes.md), [ADR-007](ADR-007-servers-and-capabilities.md) |
| **Compliance** | **Not met everywhere today:** [coverage and gaps](../../testing/REGRESSION_COVERAGE.md#adr-003). This includes the rule for something changed on another device |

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
| **003-6** | When two reads of the same list overlap, an older answer never replaces a newer one, neither on the screen nor in what is saved. Newer means asked later. This is Cithara's own rule, because Subsonic gives a list no version | The older answer can arrive last. The screen would go back to an older list, or the phone would show offline a list older than the one the user has seen |

### 003-6 in detail

- **A read without a usable list does not count.** While a newer read still runs, or after it failed, an older answer is used: an older list is better than none.
- **After a change of the user:** once a change to that list was confirmed or given up, no read sent before that moment is used.
- **After a change of server, account or folder:** no read sent before it is used.

## Not invariants

| Kind | Item |
| --- | --- |
| Design decision | "Keep on this device" is offered for a new radio station only if no attempt can have created it on the server |
| Design decision | A rating read from the server is compared by a counter of confirmed changes, not by the clock |
| Design decision | **Play reports:** a report whose delivery outcome is unknown is never repeated automatically, also after a restart. A report that was demonstrably not sent, or not handled, is kept and sent later. Delivery is not promised to happen exactly once |
| Design decision | **New playlist:** a 502, 503 or 504 without a Subsonic answer, and a 303, are unknown outcomes. The app does not send the creation again; the user decides. A playlist with the same name does not prove that it is the one |
| Design decision | **Radio, HTTP 403 and Subsonic error 60:** a specific, documented Subsonic error code takes precedence over the HTTP status. Error 60, and a 403 without such a code, are conclusive refusals, as for every other change. One exception: when such a 403 answers the request, already sent, to create a new station, the outcome is unknown. The app does not send the creation again by itself and does not offer "Keep on this device"; the user decides |
| Design decision | **Other 4xx answers:** a 4xx that has no rule of its own is a conclusive refusal for every kind of change, with retry and discard (003-2). One exception: a 413 (request too large) with `Retry-After`, which says when to try again, is a temporary failure. The change keeps waiting |
| Mechanism | Before a play report the app sends `ping`, so that a server that is down costs no play. The `ping` is not a requirement and does not promise that the report arrives |
| Mechanism | Which status and error code belongs to which outcome ([API client](../API_CLIENT_ARCHITECTURE.md) §7 to §9) |
| Ended | The temporary exception that 003-1 mentions, one repeat of a play report, ended on 2026-12-23. No exception to 003-1 is in force |
| Limitation | A play can be missing on the server: a report whose outcome is unknown is not repeated, even if it never arrived |
| Limitation | After an app update, a play or a new playlist that an older version left waiting, with no saved reason, can be sent once more. The play can then be counted twice, the playlist created twice |
| Limitation | Adding a podcast channel that is answered with a 303, or a 503 without a Subsonic answer, is still sent again. This is a known deviation from 003-1, not an exception; the podcast can then be on the server twice ([RC-01](../../testing/REGRESSION_COVERAGE.md#gaps)) |
| Limitation | **The first exchange of a play queue:** before it, the app has no earlier queue to compare with. The first save during playback can replace the queue the server holds, without a question ([ADR-002](ADR-002-outgoing-changes.md)) |
| Limitation | Subsonic gives an item no version and a write no condition. A change made elsewhere between the app's last read and its write is not noticed and can be lost without a question. A song is removed by its position, so another song can then be hit |
| Limitation | If two devices add the same song to a playlist, it can be in the playlist twice |
| Limitation | Subsonic does not say who removed or downloaded a podcast episode. Where the app cannot rule out a person, it asks before it deletes the podcast |
| Accepted risk | A share link whose answer is lost can exist on the server without the app knowing it |
| Accepted risk | Album and artist lists keep the heart saved on the phone. A heart changed on another device shows up later |
| Accepted risk | **A server that does not state a playlist's visibility:** after the user has chosen and confirmed "public" for the waiting edits shown, a change made elsewhere is not seen, and these edits can make the playlist public again (BS-000-740). It holds for these edits only: no later edit inherits the choice, and nothing becomes public without it |

### Design decision: something was changed on another device

The user changes something that was meanwhile changed on the server from elsewhere. **If both changes can be kept, both are kept. If one would be lost, the user decides.** This holds for playlists, radio stations, podcasts, share links and, once a play queue was exchanged with the server, the play queue. Each kind follows it inside the existing outbox; it is not a general conflict framework ([ADR-002](ADR-002-outgoing-changes.md)).

| Case | What the app does |
| --- | --- |
| Both changes can be kept | Keeps both, without a question. A song added on the phone is added to the playlist as it is on the server now; its place is not promised. A removed song is taken out if others were only added at the end |
| One of the two would be lost | Does not send. It says what was changed elsewhere and offers both versions; the user chooses. An edit of a radio station carries name and address together, so it always belongs here if the station was changed |
| The play queue, after a first exchange with the server | Overwrites nothing. The user chooses which queue to keep, and playback goes on |
| The playlist or radio station the user edited was deleted elsewhere | Says so and offers to discard the edit |
| The answer to the user's change was lost | Reads the server first, and asks only if the doubt remains |
| The name of a playlist, the description of a share link | The last change wins, without a question. A new name never changes the playlist's visibility, with the two exceptions below; a new description never changes the link's expiry |
| The visibility of a playlist, the expiry of a share link | If it was changed elsewhere, the app asks before it overwrites it. One accepted risk, for a visibility that the server does not state: [Not invariants](#not-invariants) |

**Two exceptions for a playlist's name** (BS-000-713). On a server that names itself as Ampache, a private playlist is renamed after a read that says private; if another device makes it public in that moment, that change is lost and the playlist stays private. A plain rename trusts the server type the app knew before: if the server behind the address has become an Ampache since, a public playlist becomes private.

**Deleting a playlist, a radio station or a podcast.** Before the deletion is sent, the app compares the item on the server with what the user saw.

| What the app finds | What happens to the deletion |
| --- | --- |
| Unchanged | It is sent, without a question |
| Changed by a person on another device | It waits. The app says that the other change would be lost, and offers to keep the item or to delete it |
| The app cannot tell whether it was changed, and the item still exists | It waits until the user confirms it. The app explains that it cannot tell |
| The comparison fails for the moment, because of the connection or the server | It keeps waiting |
| The item is reliably confirmed as already deleted | It counts as done |

- While the question is open, the item is shown again and marked. "Keep" gives up the deletion.
- **For a podcast,** a change is what a person did on another device: an episode removed, or downloaded on the server. What the server does by itself, such as new episodes that arrive, is not a change. The app asks when such a change could have been made by a person: new episodes alone never cause a question, and a comparison that fails for the moment keeps the deletion waiting.
- **Revoking a share link** is never compared and never held back by a question: waiting would prolong public access.

## Rejected alternatives

| Alternative | Reason |
| --- | --- |
| Treat HTTP 502 and 504 as "not done" when something is created | A gateway sends them also after the server has done the work (podcast channels, 2026-12-20) |
| Promise that each change is applied exactly once | The protocol gives no means to prove it |

## Where it applies

Every operation of [ADR-002](ADR-002-outgoing-changes.md), direct ones included. Details for each operation: [Offline-first architecture](../OFFLINE_FIRST.md) §7.5 to §7.7.
