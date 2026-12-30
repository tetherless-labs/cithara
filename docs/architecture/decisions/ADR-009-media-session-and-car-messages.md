# ADR-009: One event, one message in the car; errors never take controls away

| | |
| --- | --- |
| **Status** | Accepted on 2026-12-23 |
| **Decided** | 2026-12-15 (messages and codes), 2026-12-16 (content of notices), 2026-12-18 (audio session id), 2026-12-29 (the car's own sentence when the phone is needed) |
| **Related** | [ADR-008](ADR-008-documented-behaviour.md), [ADR-010](ADR-010-playback-ownership.md) |
| **Compliance** | [Coverage and gaps](../../testing/REGRESSION_COVERAGE.md#adr-009) |

## Context

Android Auto draws the screens; the app chooses only what to say and through which channel. Which messages the car really draws varies and is hardly documented. Other programs, such as an equalizer, also read the state of the app's media session.

## Decision

The car says the same as the phone for the same event, with one exception (009-1). The app sends each message with the code whose documented meaning fits, even if the car does not draw it. The app never needs to know whether a message was seen: playback recovery and the phone's screens work without it.

## Invariants

| Id | Rule | Why |
| --- | --- | --- |
| **009-1** | One event gives one message, with the phone's wording and the error code whose documented meaning fits. The code is never chosen for how the car draws it. One exception to the wording: when the driver has to use the phone, the car has its own sentence, which says to do so when it is safe | What the car draws can change with any update. A driver must not be sent to the phone while driving |
| **009-2** | A message reaches the car by a documented route, and telling it about an error never removes its playback controls | The driver must still be able to press Play |
| **009-3** | A message or error in the media session carries only the sentence, the code and the few fields needed to classify it. It names a server only by a name the user chose, never by an address, user name or token | It appears on a screen that other people can read |
| **009-4** | The session and its controllers get the audio session id of the player that is in use, also after an error or a change of player | An equalizer on the wrong id does nothing |

## Not invariants

| Kind | Item |
| --- | --- |
| Design decision | The app's own sentence replaces the player's technical error text only where the player is handed to the session. The rest of the app keeps the full error |
| Design decision | `MediaSession.setPlaybackException` is not used, because it removes the playback commands from every controller (009-2) |
| Mechanism | The wrapper around the player, the list of notices with their codes, and the length limits ([Android Auto messages](../ANDROID_AUTO_MESSAGES.md) §3 and §4) |
| Limitation | Android Auto drops some messages or never draws them ([§5](../ANDROID_AUTO_MESSAGES.md#5-applicability)) |
| Limitation | The check that a server name is not an address reads only the text. |
| Limitation | After playback moved to another player (Cast or UPnP and back), or when a session is created on a player that already has an id, a controller can report "no id" until the id changes. This is a known Media3 defect, so 009-4 is not fully met for controllers ([§5](../ANDROID_AUTO_MESSAGES.md#5-applicability)) |
| Accepted risk | While the controller for the media notification is missing, at the start and end of a session, a notice for one controller goes to all of them. It holds only a fixed sentence |

## Rejected alternatives

| Alternative | Reason |
| --- | --- |
| Drop a notice when the controller for the media notification is missing | The message would be lost |
| Choose the code that the car draws best | Its meaning would be wrong for every other reader |

## Where it applies

The media session in all editions; messages in the car in Full and Play only, because Libre has no Android Auto. Details: [Android Auto messages](../ANDROID_AUTO_MESSAGES.md).
