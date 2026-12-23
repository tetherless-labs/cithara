# ADR-004: Servers and accounts are kept apart

| | |
| --- | --- |
| **Status** | Accepted on 2026-12-23 |
| **Decided** | 2026-12-16 (changes and late answers), 2026-12-23 (strict isolation, secrets and headers) |
| **Related** | [ADR-002](ADR-002-outgoing-changes.md), [ADR-010](ADR-010-playback-ownership.md), [ADR-011](ADR-011-downloads.md) |
| **Compliance** | [Coverage and gaps](../../testing/REGRESSION_COVERAGE.md#adr-004). This ADR states the requirement; it does not claim that every case is met |

## Context

One phone can hold several servers and accounts, and the user can switch, edit or delete them while requests are running. A play recorded for the wrong person, or a change sent to the wrong server, cannot easily be undone.

## Decision

Everything saved for a server belongs to that server and account. The app shows the data of the active server only, and a switch selects other data instead of mixing it. "Library" below means the data of one server and account.

## Invariants

| Id | Rule | Why |
| --- | --- | --- |
| **004-1** | A change, a play or a position is sent and recorded only for the server and account it was made for | The maintainer does not accept the risk of a record for the wrong account |
| **004-2** | An answer that arrives after its library was removed or replaced changes nothing | It would bring old data back |
| **004-3** | Saved data of one server or account is never shown or used as another's, and removing one library leaves the others untouched | People share phones and servers |
| **004-4** | Passwords, tokens and other secrets never appear in logs, cache keys or test evidence | These leave the phone more easily than the database |
| **004-5** | A server's credentials and custom headers are never sent to an unrelated destination, such as a radio stream, a cover site or a redirect to another host | They open the user's server |

## Not invariants

| Kind | Item |
| --- | --- |
| Mechanism | The server id in table keys, the counter that marks a replaced library ("epoch"), the absence of references to the `server` table |
| Mechanism | What an edit does today: another address or username means another library, so the saved library and waiting changes are removed after a warning. Changing only `http`↔`https`, or saving a redirect the server announced, keeps them |
| Limitation | One address for each server. Several addresses for the same server stay possible, with their own approved design |
| Limitation | The app does not notice by itself that a server's library was replaced |
| Limitation | Recent searches belong to the phone, not to a server |
| Deferred | How the app treats the downloads it kept after a server's address or username was changed is not decided; the download rules still hold, and nothing here approves deleting existing downloads automatically ([ADR-011](ADR-011-downloads.md)) |

## Rejected alternatives

| Alternative | Reason |
| --- | --- |
| Rely on the current session's client for background work | The user can switch servers while the work runs |

## Where it applies

Library data, waiting changes, playback records, downloads, HTTP requests and caches. Details: [Offline-first architecture](../OFFLINE_FIRST.md) §4.2 and §7.7, [API client](../API_CLIENT_ARCHITECTURE.md) §3 to §6.
