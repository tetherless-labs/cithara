# Android Auto messages

| | |
| --- | --- |
| **Describes** | How Cithara tells the driver that something failed, is unavailable or needs attention in Android Auto. Full and Play flavours; the Libre flavour has no Android Auto. Checked against the source code and on the Desktop Head Unit (DHU) with Android Auto 18.1. |
| **Related** | [Offline-first architecture](OFFLINE_FIRST.md) §8.1 (playback failures) and §10.3 (what the car shows offline). Decisions: [ADR-008](decisions/ADR-008-documented-behaviour.md) (documented behaviour only) and [ADR-009](decisions/ADR-009-media-session-and-car-messages.md) (car messages). |
| **Paths** | `M/` is `app/src/main/java/com/gesaracino/cithara/`. `F/` is `app/src/full/java/com/gesaracino/cithara/`. |

## 1. Overview

Cithara is a Media3 media app, not a Car App Library app. It owns no screen in the car. Android Auto draws everything from four channels: the browse answer, a non-fatal session error, the player's error, and the fatal sign-in state (§2). The app chooses only the text, the channel and how long a message lasts.

Every car message reuses the phone's wording for the same situation. The exception is wording too long to read at a glance: a one-shot message fits one line of at most 80 characters.

## 2. Channels

```mermaid
flowchart LR
    subgraph Phone["Cithara on the phone"]
        CB["MediaLibrarySessionCallback<br/>CarBrowseFallback, CarBrowseMessages"]
        SN["SessionNotices<br/>(codes and texts)"]
        W["CarErrorTextPlayer<br/>(player error text)"]
        P["ExoPlayer / Cast / UPnP"]
    end
    CB -- "browse answer: list,<br/>message row" --> B["Browse screen"]
    CB -- "sign-in error<br/>(fatal state)" --> E
    SN -- "sendError: one-shot<br/>non-fatal error" --> T["Pill on the browse<br/>or playback screen"]
    P --> W -- "STATE_ERROR + message" --> E["Full-screen error<br/>on the playback screen"]
```

| Channel | What the car draws (DHU) | Lifetime |
| --- | --- | --- |
| **Browse answer** | A list. The message row is a heading above a working "Downloads" row. A sign-in error makes the browse screen show the host's "No items". | While the list is open |
| **Non-fatal session error** (`MediaSession.sendError`) | A pill that fades in 1.5 to 3 s after the send and is gone by about 7 s. Some pills are dropped at random, whatever the code. A non-fatal `ERROR_SESSION_AUTHENTICATION_EXPIRED` is never drawn. Nothing is drawn while the player holds an error or while the Assistant's overlay is on screen. | One shot. Media3 publishes the error and clears it at once. |
| **Player error** (the player's `PlaybackException`) | The playback screen is replaced by a warning icon and the message | While the error stands. An error the session's player holds is replicated to the platform session (documented); one that an immediate retry clears also reached it on a device, but only through Media3's undocumented delivery order (observed), and may not be drawn. It goes when a retry succeeds (`PlaybackRecovery`: up to 8 s for a song that is starting, 12 s for one that was interrupted), at the next Play, or on another song. |
| **Fatal sign-in state** (a sign-in error returned while browsing, replicated by Media3) | The playback screen shows the message. The resolution button is never drawn. The browse screen shows the host's "No items". | Until one of: a browse answer succeeds; the active server changes; the connection status leaves "sign-in needed" (`MediaService.observeActiveServer`) |

**Error delivery: what is guaranteed and by whom.** Cithara stays correct if a controller never observes a transient error: recovery, the failure notices and the phone's screens work from the raw player and from eventual state.

| Category | Fatal playback error |
| --- | --- |
| Application-controlled | Published through the session's player (`CarErrorTextPlayer`) with the phone's sentence, the original code and timestamp, and only the structured fields classification needs (data minimization, §4); recovery runs on the raw player (`PlaybackRecovery`, the stored-copy fallback) |
| Documented Media3 contract | Fatal errors are reported to controllers through `onPlayerError` and `onPlayerErrorChanged`, and replicated to the platform session as `STATE_ERROR` with the error's code and message. The error text is customized with a `ForwardingSimpleBasePlayer` (Media3 guide, "Control playback", "Error handling and reporting"). Timing, ordering and batching of the delivery are not documented. Verified by blocking tests for an error that persists, to a controller in the app's process and in another process (`CarErrorTextControllerRetryTest`). |
| Observed behaviour (no guarantee) | Android Auto draws the warning and the sentence on the DHU; a state that lasts only until an immediate retry may not be drawn. An error that an immediate retry clears also reached the platform session on a device (`CarErrorTextPlatformRetryTest`); that rests on Media3 delivering the player's events before a message posted from its error callback, which is not documented. Nothing in Cithara depends on it. |
| Known upstream defect (UD-1, Media3 1.9.2 to 1.11.1) | A fatal error cleared before Media3's merged controller update (an immediate retry, the stored-copy fallback) can be missed by Media3 controllers, third-party ones included, in the app's process or another. Tracked by the Media3 contract suite (§8). |
| Unverified | None for the fatal playback error |

## 3. Components

| Component | Responsibility |
| --- | --- |
| `SessionNotices` (`M/service/`) | Defines every session notice once: its error code and its string resource. `sendNotice` sends it, to every controller or to the requesting one (§4, "Routing"), and logs a failure. Also gives the server and sign-in texts to `CarBrowseMessages`. |
| `CarBrowseMessages` (`F/service/`) | Builds the browse constructs: the sign-in result and the message row. The row's own texts (title, subtitle) and the offline-search headings are its own; server and sign-in texts come from `SessionNotices`. |
| `CarBrowseFallback` (`F/service/`) | Decides between the request, the saved library, the message row and the sign-in screen. It never chooses words. |
| `CarErrorTextPlayer` (`M/service/`) | The player handed to the session: a `ForwardingSimpleBasePlayer` whose `getState()` replaces a fatal error with what controllers may see: the phone's sentence (`PlaybackFailureText`; its generic sentence if the translation fails), the code and the timestamp, and the structured classification fields as extras (`PlaybackDiagnostics`), with no cause. The getter, the state and the listener events therefore carry the same error. One instance per player for that player's life. The service asks it to re-read its player with the documented `invalidateState()` (`refresh()`) on a player swap (`handOverSession`) and before a give-up notice; nothing relies on when controllers observe the result. The service keeps working on the unwrapped player (`sessionPlayer`), whose error keeps every detail. |
| `CarServerName` (`M/service/`) | Gives the car texts the active server's display name, or none when the name is blank, is the one derived from the current server address (`ServerAddress.defaultName`, compared ignoring case and surrounding spaces), or is or contains a network address (`AddressLikeName`: a text-only check, no lookup). With none, the texts use the phone's `…_no_server` wording. Used by the server-name providers of `BaseSessionCallback` and `CarBrowseFallback`; stored names and the phone's screens are unchanged. |
| `PlaybackFailure` (`M/util/`) | Classifies an error (retry rules, reason, HTTP status, Subsonic code): by its code and structured fields for an error a controller received, by its code, message and cause for the raw player's error. It never reads a displayed sentence. |
| `OfflineStatusText`, `PlaybackFailureText` (`M/ui/`) | The phone's texts for a connection status and a playback failure, reused unchanged by the car |

## 4. Severity, channel and wording

| Class | Situation | Channel | Text |
| --- | --- | --- | --- |
| Blocking | Sign-in needed; trial ended (Play flavour) | While browsing: the fatal sign-in state. After a voice request or a mix: a non-fatal error. Trial: a non-fatal error. | "Sign in to Cithara on your phone when it's safe"; "Trial ended. Unlock Cithara on your phone when it's safe." |
| Content unavailable | A list needs the server and nothing is saved | Message row | Heading: the phone's status title ("No connection", "*server* isn't answering", "Can't connect securely to *server*", …). For a redirecting address and for "sign-in needed" the heading stays "*server* isn't answering": the phone's titles for these two statuses are not reused in the car. Offline search with nothing matching: "You're offline. Nothing saved matches." or "*server* isn't answering. Nothing saved matches." An offline search that failed: the status title. |
| Action not done | A mix refused or failed; a tapped row or station that no list of the server in use holds; a mix or voice answer that arrives after a switch of server; voice found nothing; instant mix already coming; a heart not saved | Non-fatal error | "No connection" or the status title; "Couldn't start the mix. Try again."; the phone's sentence "Couldn't play this song. Something went wrong."; "No results for “…”"; "Generating instant mix..."; "Couldn't save favorite" |
| Playback failed | The current song did not play | Player error message; a give-up with no player error sends a non-fatal error | The phone's sentence: "You're offline. Couldn't play this song." or "Couldn't play this song." and the reason |
| Status | Saved for sync, refresh results, download progress, confirmations | None | Not shown in the car: the control's state is the confirmation |

Rules:
- **Wording.**
  - A car text reuses the phone's string resource; a string the phone shows is never edited for the car.
  - No generic text ("An error has occurred") where the cause is known.
- **Channels.**
  - Only the four channels above.
  - No Android `Toast` from the service (it appears on the phone, not in the car), no notification as a car message, no list row that does nothing.
  - A command result (`SessionResult`) is not a message: platform controllers never receive it.
- **Codes.** A notice uses the code whose documented meaning matches the event (Media3 `SessionError`, the Android for Cars pages, the Assistant error guidance), never a code chosen for how a host draws it. What Android Auto does not draw is recorded in §5 as a platform limitation.

  | Event | Code |
  | --- | --- |
  | No connection; server not answering; a song given up; a tapped row or station that cannot be played | `ERROR_IO` |
  | A mix that failed online; a heart not saved | `ERROR_UNKNOWN` |
  | Instant-mix tap rejected while a mix is coming | `ERROR_INVALID_STATE` |
  | Voice request that found nothing | `ERROR_NOT_SUPPORTED` |
  | Sign-in needed: the browse result (fatal state) and the notice after a voice request or a mix | `ERROR_SESSION_AUTHENTICATION_EXPIRED` |
  | Trial ended | `ERROR_SESSION_PREMIUM_ACCOUNT_REQUIRED` |

  Not drawn by Android Auto 18.1 on the DHU, and documented in §5: a non-fatal `ERROR_SESSION_AUTHENTICATION_EXPIRED`; any notice right after a refused Play.
- **Routing.** A notice for every controller uses the broadcast form of `sendError`. A notice for the requesting controller goes to it directly when it is a Media3 controller. When it is a platform controller (the car), which reads the platform session, the notice goes through the media notification controller, the route Media3 documents for the platform session. Either route updates the platform session once. **Accepted edge case:** while Media3 is still connecting the media notification controller (session start) or after it is gone (teardown), the notice goes out in the broadcast form. Connected Media3 controllers then receive it too. No app screen handles a session error, and the per-controller notices carry only a fixed sentence and no extras. Dropping the notice instead would lose it. A request from System UI (the phone's media controls) reaches the callback as the media notification controller itself, so its notice goes there directly.
- **Media3 APIs.**
  - `sendError`, `getMediaNotificationControllerInfo`, `setLibraryErrorReplicationMode`, `clearReplicatedLibraryError`, `ForwardingSimpleBasePlayer`, the `PlaybackException` extras and `EXTRAS_KEY_CONTENT_STYLE_GROUP_TITLE` are `@UnstableApi`. Media3 has no stable equivalent for non-fatal errors, library error replication, the player error text or group titles.
  - `ControllerInfo.getControllerVersion()`, the resolution-extras keys and `notifyChildrenChanged` are stable.
  - A Media3 upgrade can change unstable APIs without notice.
- **Length.**
  - A one-shot text is at most 80 characters, 30 in Japanese; a persistent text at most 120.
  - `CarMessageTextsTest` checks every locale. One-shot Japanese texts over 30 characters are listed in it as recorded deviations.
- **Localization.**
  - Every text is a resource in every locale, read through the service's localized context.
  - A text changed for the car is changed in every locale in the same change.
  - No exception text, server text or identifier reaches the car.
- **Data minimization.** A player error or a notice exposed through the session carries only the displayed sentence, the code, the structured fields classification needs (`HTTP_STATUS`, `SUBSONIC_CODE`) and, for the sign-in notice, the action that opens the app: no host name, IP address, URL, credential, token or user name, in the message, the extras or a cause. The server is named only by a display name that is not an address. A name derived from the current server address, or a name that is or contains a network address, gives the phone's generic wording for the connection status, for example "The server isn't answering" (`CarServerName`). Recognized: IPv4 and IPv6 literals (bracketed, with a zone or a port), host names with a domain suffix (`.local` included), a host or single label with a port, and URLs (paths, queries, credentials). Each whitespace-separated word is checked, so a "Copy of" prefix in any language, at any depth, does not hide an address. **Limits:** the check reads only the name's text and cannot know its origin. An address written in an unrecognized form (spelled out, split by spaces, a single-label host without a port such as `NAS`) can still reach the car. Some names that only look like addresses are replaced (`Mr.Smith` with no space, `Room:2`, `300.1.1.1`); the user accepted this in favour of privacy. Tests: `AddressLikeNameTest` (parameterized), `CarServerNameAddressTest` (every app language's "Copy of"), `CarServerNameTest`. The raw player's error keeps the full detail inside the app (`CarErrorTextPlayerDataMinimizationTest`).
- **Safety.** A text that sends the driver to the phone says to do it when it is safe (car quality guideline VI-1).
- **No `setPlaybackException`.** `MediaSession.setPlaybackException` is never used: it removes the player commands from every controller (`NoSessionPlaybackExceptionAuditTest`).
- **One event, one notice.** A notice is never queued for later. A notice for every controller uses the broadcast form.

## 5. Applicability

| Area | Status | Note |
| --- | --- | --- |
| Android Auto (Full, Play) | Applicable | — |
| Phone screens | Not applicable | The phone has its own bars, sheets and empty states. No phone screen listens to session errors. |
| Media notification | Partially applicable | It keeps its own text, "Playback stopped: this song isn't available offline." (`PlaybackNotice`). |
| Voice requests | Partially applicable | The Assistant answers them. When the app is signed out, a voice request does not reach it: once the car has browsed, the session is in the fatal sign-in state with no actions, so the car shows that state's sign-in sentence instead. |
| Voice "No results" | Partially applicable (Gemini behaviour) | **App:** publishes one non-fatal error, `ERROR_NOT_SUPPORTED`, with the phone's sentence "No results for “…”"; playback is not touched. **Platform**, observed on the DHU: Android Auto draws the app's sentence as a pill, unless it is dropped or Gemini's overlay is still on screen. About 10 s later Gemini adds its own caption "Si è verificato un problema." and speaks "Questi contenuti non sono disponibili al momento. Quando puoi farlo in sicurezza controlla l'app e continua." The caption follows any voice error, whatever the code. Gemini's audio focus pauses playback while it listens, and the app resumes when focus returns. |
| Media3 controllers (the phone app's own included, and third-party ones) | Partially applicable (known upstream defect, accepted difference) | **App:** their state carries the phone's sentence, the code, the timestamp and the structured classification fields, nothing else (§4; getter, state and events agree); no phone screen or recovery path depends on observing a transient error (`PlayPauseRuleErrorInvarianceTest`). **Documented:** a fatal error is reported to them (§2). **Known upstream defect UD-1:** an error the app clears at once can be missed; an error that persists (a delayed retry, no recovery) reaches them. **Audio session id:** the id of the session's player reaches them and its changes are reported (`Media3AudioSessionIdContractTest`). **Known upstream defect UD-3:** after a player swap (Cast or UPnP and back), or for a session created on a player that already has an id, they report `C.AUDIO_SESSION_ID_UNSET` until the id changes; no Cithara feature reads it there (the equalizer uses the raw player's id). **Accepted difference (b)** (difference (a), the audio session id, ended with Media3 1.10.1): they receive the wrapper's changes as Media3 merges them, with timeline reasons derived by `SimpleBasePlayer` when the raw player gives none (observed: `Media3ObservedBehaviourTest`); the only reason the app reads, `PLAYLIST_CHANGED` for a new queue size, still arrives (`LegacyQueueAccessThroughWrapperTest`). |
| Sign-in after a voice request or a mix | Partially applicable (Android Auto limitation) | **App:** one non-fatal `ERROR_SESSION_AUTHENTICATION_EXPIRED` with the sign-in sentence and the "Open Cithara" extras, the same from both paths. **Platform:** Android Auto never draws a non-fatal error with this code (DHU probe). While signed out a voice request does not reach the app (see "Voice requests"), so the notice has not been seen on a head unit; unit tests cover the app's part. |
| Instant mix already coming | Applicable | A tap while a mix is being fetched, or less than 10 s after the last one, changes nothing and publishes one `ERROR_INVALID_STATE` with the phone's "Generating instant mix..."; the car draws it. A notice is used because no documented channel tells the car that a custom action is in progress: Media3's custom-command progress does not reach platform controllers. The phone shows its own message at every tap. |
| A heart tapped in the phone's media notification | Partially applicable | A failed save is sent to the requesting controller. Media3 hands the callback the media notification controller for a request from System UI, so the notice goes to it and on to the platform session, which a connected car also reads. Whether the car draws it is not verified (§5, last row). |
| Android Automotive OS | Not applicable | No Automotive build |
| Retry button, "Try again", "Sign in again" | Intentional exclusion | A media app cannot add buttons to the car's messages. Play retries; the sign-in text points to the phone. |
| Trial ended in the car | Partially applicable (Android Auto limitation) | A Play request refused after the trial publishes the notice, but Android Auto does not draw it (DHU: drawn 0 of 5 published, 3 with `ERROR_SESSION_PREMIUM_ACCOUNT_REQUIRED` and 2 with `ERROR_IO`). The phone's "Cithara is locked" notification is what tells the person. |
| Display on a head unit, unit-tested only | Not verified | Verified by unit tests of the app's part (what is sent, with which text and code); these tests are not evidence of what Android Auto draws. Each item lacks a head-unit check for this reason: the sign-in notice after a voice request or a mix (see its row); "Couldn't save favorite" (no safe way to make a local save fail); a mix that fails online and the status titles other than "No connection" and "isn't answering" (they need a server that answers with an error, a certificate or name fault, or a gateway error); an offline search whose saved query itself fails (no safe trigger); the sign-in state being cleared when the server accepts the credentials again (it needs a server that refuses and then accepts them); one notice drawn once with two platform controllers connected (it needs a second controller); the notice for a tapped row or station that no list of the server in use holds (it needs a car list left on screen across a server switch). |

## 6. Design patterns

| Pattern | Kind | Purpose | Application | Participants | Scenarios | Rationale | References |
| --- | --- | --- | --- | --- | --- | --- | --- |
| Decorator (Media3 `ForwardingSimpleBasePlayer`) | Software design pattern | Change one property of the player's state at one boundary | Only the session gets the wrapper; the service keeps the raw player | `CarErrorTextPlayer`, `BaseMediaService` (`wrap`, `handOverSession`, `sessionPlayer`), the Media3 session | A song fails (§7) | Media3's documented way to customize a fatal error. `setPlaybackException` would remove every controller's commands. | `CarErrorTextPlayerTest`, `CarErrorTextPlayerDataMinimizationTest`, `CastStatesThroughSessionWrapperTest`, `SessionPlayerThreadAuditTest`, `SessionPlayerWrapperAuditTest` |
| Catalogue of messages | Application-specific approach | One definition of each notice's code and text | Every session notice is built by `SessionNotices` and sent through `sendNotice` | `SessionNotices`, `BaseSessionCallback`, `BaseMediaService`, `MediaLibrarySessionCallback`, `CarBrowseMessages` | Mix refused, voice, busy, heart, trial | One place to change wording and codes; tests compare entry points | `SessionNoticesTest`, `MixNoticeParityTest`, `CarNoticeSourceAuditTest` |
| Stand-in row | Application-specific approach | Give the driver a way out instead of an empty list | A heading above a working "Downloads" row | `CarBrowseFallback` (decides), `CarBrowseMessages` (builds) | A list with nothing saved; an offline search with no match | Media apps cannot draw their own empty state | `MediaLibrarySessionCallbackFallbackTest` |

## 7. Scenario: a song fails while driving

```mermaid
sequenceDiagram
    participant P as ExoPlayer
    participant S as BaseMediaService
    participant W as CarErrorTextPlayer
    participant M as Media3 session
    participant C as Android Auto
    P->>S: onPlayerError (network error)
    P->>W: state changed
    W->>M: onPlayerError: same code, structured fields only; message "You're offline. Couldn't play this song."
    M->>C: STATE_ERROR + message (documented replication)
    C->>C: full-screen warning with the message
    S->>S: PlaybackRecovery retries for up to 8 or 12 s
    alt a retry succeeds
        P-->>M: playing, no error
        M->>C: normal playback screen
    else no answer in time
        S->>S: gives up (stop keeps the error, the car keeps the warning)
        Note over S,C: The phone shows its bar with Retry. The car's Play retries.
    end
```

Without the wrapper the car showed ExoPlayer's "Source error", and the app's own notice was hidden behind it.

## 8. Media3 upgrades

The car behaviour above rests on `@UnstableApi` Media3 behaviour (§4, "Media3 APIs"), which a Media3 release can change without notice. A Media3 upgrade is therefore complete only after the revalidation below.

- **Record.** `app/src/test/resources/android-auto/media3-validation.properties` holds the Media3 version last validated on Android Auto, the Android Auto version and the date.
- **Contract suite.** Tests of the Media3 contracts Cithara relies on. A known upstream defect is marked per test with `@KnownUpstreamDefect` (issue, affected Media3 versions). On those versions an assertion failure that matches the defect's declared failure is reported as a known failure; any other failure blocks; a pass is reported as unexpected so the entry can be reviewed. `Media3ObservedBehaviourTest` records Media3 behaviour that is not documented (merged updates, when a refresh is seen), checked on 1.9.2 and 1.11.1: a failure there means re-reading the documentation and the accepted differences (§5), not an app defect. CI's "Media3 contract report" step lists them. Application tests stay blocking.
- **Tripwire.** `Media3AndroidAutoValidationTest` fails when the Media3 version on the classpath, or the `media3` entry of `gradle/libs.versions.toml`, differs from the record. A catalogue bump and a transitive change both trip it.

**Known upstream defects.** Each Media3 upgrade re-checks them (steps 1 and 2 below):

| Defect | What happens | Media3 versions | Tracked by |
| --- | --- | --- | --- |
| UD-1 | §2 | 1.9.2 and 1.11.1 | Contract tests (`Media3FatalErrorDeliveryContractTest`, `CarErrorTextControllerRetryTest`) |
| UD-2 (androidx/media issue #3467) | ExoPlayer can report `isLoading` in `STATE_ENDED` or `STATE_IDLE`; `ForwardingSimpleBasePlayer`, and so `CarErrorTextPlayer`, then throws `IllegalArgumentException` and the app's process ends. Not reproduced in Cithara: a live HLS check through the real service (interruptions, recovery, stream terminations) never saw it | 1.9.2 and 1.11.1; fixed in 1.12.0 | No test: it cannot be triggered on demand. The release notes (step 1). No app-side workaround |
| UD-3 | §5: after a player swap, or for a session created on a player that already has an id, a controller reports `C.AUDIO_SESSION_ID_UNSET` until the id changes (`PlayerWrapper.createInitialPlayerInfo`); also without the wrapper | 1.9.2 and 1.11.1 | Contract tests (`Media3AudioSessionIdContractTest`) |

| Step | What to do |
| --- | --- |
| 1. Read | The release notes of `media3-session` and `media3-common`, for changes to non-fatal errors (`sendError`), library error replication, `ForwardingSimpleBasePlayer` and `SimpleBasePlayer`, the media notification controller and the `MediaConstants` keys of §4 |
| 2. Unit | The Media3 contract suite (`com.gesaracino.cithara.media3contract`): a known upstream defect that no longer fails is reported as an unexpected pass, and its `@KnownUpstreamDefect` entry is reviewed; a failure on a version not listed in that entry blocks. Then `SessionNoticesTest`, `CarErrorTextPlayerTest`, `SessionPlayerWrapperAuditTest`, `BaseSessionCallbackTest`, `MediaLibrarySessionCallback*Test`, `MixNoticeParityTest`, `SignInRecoverySourceTest`, `NoSessionPlaybackExceptionAuditTest`, `PlaybackDiagnosticsTest`, `CarErrorTextPlayerDataMinimizationTest`, then the three unit suites |
| 3. Device | On an emulator, never the developer's own device, with an explicit `ANDROID_SERIAL`: the `service` package (`connectedFullDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.package=com.gesaracino.cithara.service`), which holds the platform-session, cross-process and notice-routing tests. The connected results do not show skip messages, so check the device log for `KNOWN UPSTREAM DEFECT`: exactly the `@KnownUpstreamDefect` entries of those tests, and no `MEDIA3-CONTRACT UNEXPECTED-PASS` |
| 4. Head unit | On the DHU (protocol in `tools/api-compat/README.md`), with a test server or a dedicated test account for anything that may write (scrobbling off alone is not enough: [test environment, safety rules](../../tools/api-compat/README.md#safety-rules)), check that each is drawn as §2 and §5 describe: (a) offline, a song not on the phone: the full-screen error with the phone's sentence; (b) the instant-mix button tapped twice: "Generating instant mix..."; (c) a voice request that finds nothing: "No results for “…”"; (d) offline, a mix started from a list: "No connection"; (e) signed out: the sign-in sentence on the playback screen, gone after signing in on the phone without reconnecting |
| 5. Record | All checks match: update `media3.version`, `androidAuto.version` and `validated.on` in the same change as the upgrade, and list the checks in the change's description. A check differs: correct the code, or document the new platform behaviour in §5, before updating the record. |

## 9. References and terms

| Term | Meaning here |
| --- | --- |
| Platform session | The Android framework media session (`android.media.session.MediaSession`) that Media3 keeps in step with its own session. Android Auto and the system media controls read it. |
| Platform controller | A controller of the platform session, such as Android Auto |
| Media3 controller | A Media3 `MediaController` or `MediaBrowser` connected to the session, in the app (the phone's screens) or in another app |
| Media notification controller | The Media3 controller that serves the media notification. Media3 routes per-controller commands and errors for the platform session through it. |
| Notice | A non-fatal session error sent with `sendError` (§2) |

- `M/service/SessionNotices.kt`, `M/service/CarErrorTextPlayer.kt`, `M/service/BaseMediaService.kt`, `M/service/BaseSessionCallback.kt`, `M/util/PlaybackFailure.kt`
- `F/service/CarBrowseMessages.kt`, `F/service/CarBrowseFallback.kt`, `F/service/MediaLibraryServiceCallback.kt`, `F/service/MediaService.kt`
- Android for Cars: "Handle errors" for media apps; car app quality guideline VI-1; Design for Driving writing guidelines (120 characters, 80 per line)
