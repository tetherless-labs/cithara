# ADR-005: A pull asks the server; an automatic refresh stays quiet

| | |
| --- | --- |
| **Status** | Accepted on 2026-12-23 |
| **Decided** | 2026-12-19 (a pull asks the server), 2026-12-27 (message bar in place of a dialog; no message for a slow server; partial failure), 2026-12-29 (a second pull without a network; the message names the cause; the exception for an item that no longer exists) |
| **Related** | [ADR-001](ADR-001-offline-first.md), [ADR-006](ADR-006-no-circuit-breaker.md) |
| **Compliance** | **Not met everywhere today:** [coverage and gaps](../../testing/REGRESSION_COVERAGE.md#adr-005). A screen that does not meet it has a defect, not an exception |

## Context

A user who pulls a list down wants to know what the server has now. An answer from a cache, or a spinner that turns for a whole network timeout, does not give them that.

## Decision

An explicit pull to refresh always tries to get new content from the server, and gives clear feedback within three seconds. A refresh that the app starts by itself keeps its caching rules and does not interrupt, with one exception (005-3).

## Invariants

| Id | Rule | Why |
| --- | --- | --- |
| **005-1** | One pull starts one refresh. It sends the content request, or each of the requests the screen needs, to the server whenever the device has a network. Without one it sends nothing and says so at once | The user asked for it. A known limitation of the code never weakens this rule |
| **005-2** | The spinner of a pull stops after at most 3 seconds. Saved content stays visible and usable, and the user learns the result. A slow server is never called offline | Nobody should watch a network timeout |
| **005-3** | An automatic refresh reports quietly and never interrupts the user because a server cannot be reached. One exception, for an item that no longer exists, is named below | The user did not ask for it |

### 005-1 in detail

- **Screens:** every screen with server content that can be refreshed, including folders, the podcast catalogue and podcast channel pages. Not the sign-in screen: its refresh checks the server, not content.
- **Freshness:** a pull ignores the app's freshness times and waiting times, and the HTTP cache where necessary. Asking the server "has this changed?" and getting a 304 is fine. Accepting a cached answer without asking is not.
- **A check is not a refresh.** Asking whether the server is there never replaces the content request. When the check answers, the content request follows by itself.
- **No duplicates:** a screen that needs several endpoints may ask each of them, once. One pull causes no duplicate content request and at most one message at a time. If the network is lost while a pull runs, a second pull says so at once, and the end of the first brings no second message for the same thing.

### 005-2 in detail

| Case | Spinner | Content | Message |
| --- | --- | --- | --- |
| Success within 3 s | Stops | Updated | None |
| The connection definitely failed | Stops at once | Saved content stays | Message bar that names the cause (below) |
| No answer yet after 3 s | Stops | Saved content stays. The request goes on where that is useful, and a valid late answer is applied | None. If the request fails later: message bar that names the cause (below) |
| Some of the requests failed, others succeeded | Stops when all have ended, at the latest after 3 s | What arrived is updated, saved content stays for the rest | Message bar: not everything was updated. Its retry asks only for what failed |
| Nothing saved | Stops as above | Empty state that says what happened, or that the server is taking longer while the request goes on | With a retry action once it has ended |

- **The message names the cause,** the first that fits:
  1. the phone has no connection;
  2. no secure connection can be made to the server (TLS, certificate);
  3. the server's name cannot be found (DNS);
  4. the server cannot be reached: no connection was made, also when the attempt ran out of time;
  5. the server is not answering: the connection was made and no answer came.

  An error, an unreadable answer or a missing list says that the content could not be updated.
- A message interrupts nothing and offers a retry where it helps.
- **A late answer** is applied only if it is still valid: for the same server and account ([ADR-004](ADR-004-server-and-account-isolation.md)), not older than what is already saved, and never over a waiting local change ([ADR-003](ADR-003-outcomes-and-answers.md)).
- **The 3 seconds concern only how the screen responds.** They never set, shorten or replace a network timeout.

### 005-3 in detail

**The only exception:** an automatic refresh may interrupt when the server reliably confirms, with a clear answer for that item, that the item shown no longer exists. A playlist page then asks in a dialog; an album or artist page closes with a message. A network failure, a time-out, a temporary error of the server or an unclear answer never does this: the refresh stays quiet.

## Not invariants

| Kind | Item |
| --- | --- |
| Design decision | The requirement is met with the existing mechanisms: no circuit breaker, no new retry framework, no stored availability |
| Mechanism | How a screen combines the reachability check, the request and its message |

## Rejected alternatives

| Alternative | Reason |
| --- | --- |
| Let cached content satisfy a pull | The user could not tell whether the server was asked (2026-12-19) |
| A dialog for each failure and for a slow server | It interrupts the user, and with a server that is often slow it comes at almost every pull (2026-12-27) |

## Where it applies

All screens named above. Waiting local changes and the outbox are never affected by a refresh ([ADR-003](ADR-003-outcomes-and-answers.md)). Today's behaviour, screen by screen: [Offline-first architecture](../OFFLINE_FIRST.md) §6.3 and §10.5.
