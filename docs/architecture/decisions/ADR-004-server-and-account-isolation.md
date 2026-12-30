# ADR-004: Servers and accounts are kept apart

| | |
| --- | --- |
| **Status** | Accepted on 2026-12-23 |
| **Decided** | 2026-12-16 (changes and late answers), 2026-12-23 (strict isolation, secrets and headers; edits of a saved server), 2026-12-24 (an edit of the server in use; redirects of songs and downloads), 2026-12-29 (redirects of ordinary requests and covers; keys of downloads; client certificates) |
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
| Design decision | An edit of a saved server never passes downloads to another account or library. Another username, or an address the user calls another library, is saved as a new entry when downloads would mix; the old entry stays as it is |
| Design decision | A change of address only keeps the entry, its downloads and its unsent changes after the user confirms that it is the same library. The number of unsent changes is shown, and they go to the new address. Another username is never confirmed this way. Cancel changes nothing |
| Design decision | An address changes from `https` to `http` only after an explicit question, which says that waiting downloads will use the unencrypted connection. They follow to `http` only after that answer |
| Design decision | Without downloads and unsent changes, an edit works as before, apart from the question about `https` to `http` and the end of the session (next row) |
| Design decision | An edit of the server in use that changes the account or library ends the session before the entry is written, as signing out does. Playback stops, and the app signs in to the edited entry again. No other edit interrupts playback |
| Design decision | A stored media address gets an account's sign-in data only when its address and username are those of that account |
| Design decision | A redirect of a song or of a download, in the app or to a folder, is never taken from `https` to `http`. Sign-in data in the address goes only to the origin of the request (scheme, host and effective port, RFC 9110 §4.3.1), and authentication and custom headers only to the server's own origin. Every step of a chain is checked. A redirect that carries no sign-in data is followed |
| Design decision | A redirect of an ordinary request to the server, or of a cover, is checked at every step of a chain. The app compares the origin of the new address (scheme, host and effective port) with the origin the sign-in data belongs to. Sign-in data, in a header or in the address, is never sent to another origin and never from `https` to `http`, also when the server repeats it in the new address. Where the app cannot guarantee this, it does not follow the redirect. A redirect without sign-in data may be followed only when every condition that applies is met. The app tells the user that the server's address redirects, so that it can be corrected |
| Design decision | The keys of downloads are built only from identifiers, such as those of the server, the account and the item. The change to such keys is planned and is completed before any public distribution. It keeps finished downloads playable offline without a new download, and keeps accounts apart |
| Design decision | A client certificate belongs to one server. It is offered only to that server's origin: the same scheme, host and port |
| Mechanism | A change of only `http`↔`https` keeps the entry without the library question, and so does a redirect the server announced when there are no downloads. An edit that writes over an entry with another address or username removes its saved library and unsent changes, after a warning if changes are unsent |
| Limitation | One address for each server. Several addresses for the same server stay possible, with their own approved design |
| Limitation | The app does not notice by itself that a server's library was replaced |
| Limitation | Recent searches belong to the phone, not to a server |
| Limitation | Downloads that an edit mixed before these rules existed stay mixed. Nothing here approves deleting existing downloads automatically ([ADR-011](ADR-011-downloads.md)) |

## Rejected alternatives

| Alternative | Reason |
| --- | --- |
| Rely on the current session's client for background work | The user can switch servers while the work runs |

## Where it applies

Library data, waiting changes, playback records, downloads, HTTP requests and caches. Details: [Offline-first architecture](../OFFLINE_FIRST.md) §4.2 and §7.7, [API client](../API_CLIENT_ARCHITECTURE.md) §3 to §6.
