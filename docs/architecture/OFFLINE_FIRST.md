# Offline-first architecture

| | |
| --- | --- |
| **Describes** | `main` at `04c90cdd`, Room schema 37; answers, writes, lists and the server profile as of the changes after `98cc6dcf` (2026-12-25); pull to refresh as of the changes after `c3b165cb`, lists that are not whole, playlist answers, unconfirmed changes and the purge limit as of the changes after `c51c6f25` (2026-12-28); the visibility of playlists as of the changes after `d1b37c8f` (2026-12-31). Checked against the source code. |
| **Related** | [API client architecture](API_CLIENT_ARCHITECTURE.md) covers requests, sign-in, the HTTP cache and answer classification. The [decision index](decisions/README.md) lists the architecture decisions; the [regression coverage](../testing/REGRESSION_COVERAGE.md) lists the tests that protect them. |
| **Paths** | `M/` is `app/src/main/java/com/gesaracino/cithara/`. `F/` is `app/src/full/java/com/gesaracino/cithara/` (Full and Play flavours only). |

**Contents:** [1 Overview](#1-overview) · [2 Architecture](#2-architecture) · [3 Components](#3-components) · [4 Local data](#4-local-data) · [5 Connectivity and reachability](#5-connectivity-and-reachability) · [6 Reading data](#6-reading-data) · [7 Writing data](#7-writing-data) · [8 Playback and downloads](#8-playback-and-downloads) · [9 Design patterns](#9-design-patterns) · [10 Applicability, boundaries and gaps](#10-applicability-boundaries-and-gaps) · [11 End-to-end scenarios](#11-end-to-end-scenarios) · [12 Architectural decisions](#12-architectural-decisions) · [13 Open inconsistencies](#13-open-inconsistencies) · [14 Glossary](#14-glossary)

## 1. Overview

Cithara plays music from one or more Subsonic or OpenSubsonic **saved servers**. The **active server** is the one in use. Offline-first means three things:
- **Saved data first:** screens show what the phone has saved and refresh it from the active server in the background.
- **Changes later:** changes are stored on the phone first and delivered later.
- **Offline on evidence:** the app treats the server as away only on evidence, and never polls it.

**Offline** is a state of the app, not of the device. The server can be away while the phone has a network. A **LAN-only Wi-Fi** (no internet, never validated by Android) is a normal way to reach a home server.

The architecture covers library browsing and every user change aimed at the server. Some features are network-only, phone-only, or have gaps; [§10](#10-applicability-boundaries-and-gaps) classifies the whole app.

| ID | Principle | How the code enforces it |
| --- | --- | --- |
| P1 | Saved data first | Cached screens observe Room, the on-device database. A server answer updates Room; a failure keeps the saved copy. |
| P2 | One offline definition | `offline = no usable network OR active server UNREACHABLE` (`OfflineMode`). |
| P3 | Offline only on evidence | A connect-phase failure or a failed probe marks the server unreachable. A slow or cut-off request starts at most one confirming probe. |
| P4 | No polling | While the server is away, pings go out only on listed events ([§5.4](#54-pings)), and other requests only as listed in [§5.5](#55-what-contacts-an-unreachable-server). Every automatic retry is bounded. |
| P5 | Changes are durable intents | A change is saved for its server, with a revision, before any delivery. Only outbox processors deliver it. |
| P6 | Data belongs to a server | Saved rows are keyed by `server_id`. A purge cancels the running passes and advances a per-server **epoch**, so a late answer does not restore purged data (limit: G-22). |
| P7 | One screen-state model | Sections and screens derive their state from one decision table ([§6.4](#64-screen-states)). |
| P8 | Nothing pending is invisible | Pending changes are shown, counted, listed and resolvable ([§7.8](#78-making-pending-changes-visible)). |

## 2. Architecture

```mermaid
flowchart TB
    subgraph Presentation
        UI["Screens, sections, Android Auto browse tree"]
        VM["ViewModels: section state, ReconnectGate, PullController, ManualRefresh"]
    end
    subgraph DataLayer["Data layer"]
        Repo["Repositories and snapshot stores"]
        Sync["Synchronizers and SyncCoordinator"]
        Outbox["Outboxes and their processors"]
    end
    subgraph Phone["On the phone"]
        Room[("Room database")]
        Caches[("HTTP, artwork and streaming caches, downloads")]
    end
    subgraph NetworkLayer["Network layer"]
        Client["Subsonic client: OkHttp and interceptors"]
        State["Connection state: OfflineMode, ServerReachability, ConnectivityMonitor"]
    end
    Server[("Active music server")]
    Jobs["WorkManager jobs"]

    UI --> VM --> Repo
    Repo <--> Room
    Repo --> Sync --> Client
    Sync --> Room
    Repo --> Outbox --> Room
    Outbox --> Client --> Server
    Client <--> Caches
    Client -. "evidence" .-> State
    State -. "offline flag, reconnects" .-> VM
    State -. "offline gate" .-> Sync
    State -. "offline gate" .-> Outbox
    Jobs --> Sync
    Jobs --> Outbox
```

`LibraryRuntime.start` is the only process-wide hook (`M/library/LibraryRuntime.kt`). It is the last statement of `App.onCreate`, and runs in the main process only:

| Hook | Reacts to | Does |
| --- | --- | --- |
| Active-server hook | First server id, then every change of it | Requests outbox, like and play delivery; migrates resume points; assigns playlists without a server. |
| Reconnect delivery | Each rise of the reconnect count | The counted-reconnect delivery ([§7.3](#73-when-delivery-runs)), including downloads. |
| Sign-in resume (`OutboxAuthResume`) | Process start, then each `signInCleared` | Moves changes paused for sign-in back to pending ([§7.6](#76-sign-in-pause-and-resume)). |
| Gateway-cleared delivery | `gatewayCleared`, at most once per 5 min per server | Delivery without resetting the likes' attempt counts. |
| Server profile refresher | First server id and every change of it; then each counted reconnect until a refresh succeeds | `ping` and `getOpenSubsonicExtensions` fill the server profile ([API client §8](API_CLIENT_ARCHITECTURE.md#8-knowing-the-server)). |
| Background sync controller | Active server and settings | Keeps the periodic and catch-up refresh jobs in line. |

## 3. Components

There is no dependency-injection framework. `LibraryGraph` and `NetworkGraph` are lazy composition roots that build these components.

| Area | Component | Responsibility | Code |
| --- | --- | --- | --- |
| Connection state | `ConnectivityMonitor` | The single default-network callback. Publishes `isConnected` and `NetworkSnapshot` (transport, validated, captive portal, metered). Starts the network-change probe. | `M/core/network/` |
| | `ServerReachability` | Reachability of the active server and its condition: failure cause, server problem, sign-in flag. Owns every probe. Emits `signInCleared` and `gatewayCleared`. Resets on a server change. Kept in memory, per process. | |
| | `ServerReachabilityInterceptor`, `FailureCause` | Turn each request to the active server into evidence ([§5.2](#52-reachability-and-evidence)). | |
| | `OfflineMode` | Combines the two sources into `isOffline` / `current()`, the detailed `status` and the reconnect count. | |
| | `ReconnectCounter` | Counts offline→online transitions where the sources are written, so none is lost. | |
| | `ManualRefresh` | The step before a user pull: says whether the device has a network. It sends no probe and does not wait ([§6.3](#63-refresh-triggers)). | |
| | `PlayServerCheck` | The check before the user's Play or Retry while the server is `UNREACHABLE` ([§5.4](#54-pings)). | |
| | `SignInSignals`, `PingSignInState` | Set and clear the sign-in flag from syncs, writes, downloads and ping answers. | |
| Read path | `AlbumLibraryRepository`, `ArtistLibraryRepository`, `StarredRepository`, `CatalogueRepository` | Observe Room for the active server. Start revalidation passes. Register observed keys for reconnects. | `M/library/album`, `artist`, `starred`, `catalogue` |
| | `*Synchronizer` classes: AlbumCatalogue, AlbumList, ArtistIndex, GenreIndex, PlaylistCatalogue, Starred | Fetch one resource and write it to Room in transactions ([epoch fence](#62-a-revalidation-pass): not all of them). The album-list, album-catalogue and artist-index passes keep the stored favourite value of rows already saved ([§10.6](#106-limitations-by-design)). | same, `genre`, `playlist` |
| | `BookmarkSynchronizer` | Continue listening's bookmark read, a pass on `BOOKMARKS`. The request is sent with no lock held. Under the fence it records the attempt and merges the answer into the saved resume points (`Preferences`, not Room). A bookmark at position 0, or without a position (Navidrome omits it at 0), is on the server but is never a resume point; a list with [entries without an id](#when-an-answer-replaces-saved-data) removes less (`LibraryRemoteDataSource.getBookmarks`). | `M/library/bookmark/` |
| | `SavedLinkLookup`, `ArtistLinkLookup` | Item links: offline the saved item opens with no request; online the server is asked, and a saved copy answers only when the server gives no usable answer. | `M/repository/` |
| | `PlaylistDetailStore`, `AlbumExtrasStore`, `ArtistExtrasStore`, `SavedSongListStore` | Save answers that screens requested, for later offline use. | |
| | `SyncPolicy`, `SyncCoordinator`, `SyncStateStore` | Freshness and cooldown rules; single-flight per sync key; `library_sync_state`. | `M/library/sync/` |
| | `ReconnectRevalidator` | On a reconnect, re-runs the observed keys. A key whose last attempt failed is forced. | |
| | `BackgroundSyncController`, `SyncScheduler`, `LibrarySyncRunner`, `CatchUpRouter` | Periodic and catch-up refresh in WorkManager. | |
| | `CacheUtil.offlineInterceptor` | Answers network-only reads from the HTTP cache ([§6.1](#61-read-strategies)). | `M/subsonic/utils/CacheUtil.java` |
| Write path | `OutboxStore` | Fenced, transactional enqueue, discard, retry and sign-in resume of `outbox_entry` rows, and the two short steps of a delivery: `claim` and `commit` ([§7.7](#77-fences-and-guarantees)). | `M/library/outbox/` |
| | `OutboxProcessor` and one `OutboxHandler` per change kind | One bounded delivery pass per server. Sends with no lock held, maps results to row states, applies the backoff and works out the wake-up time. | |
| | `OutboxDelivery` | Travels with a send: the server client and epoch captured at the claim. Every request of the send uses that client and starts only while the epoch holds; side effects of the answer are recorded only while it holds. | `M/library/outbox/` |
| | `OutboxWriteClient` | Sends each write once, with no retry and no followed redirect, and classifies the answer ([§7.5](#75-how-an-answer-is-classified)). | |
| | `PlaylistMetadataOutbox` | Playlist create, delete, metadata and track changes, with its own pass, temporary ids, Undo and conflicts. | `M/library/playlist/` |
| | `FavoriteOutboxProcessor`, `FavoriteIntentWriter` | Likes: the latest intent per item, with in-memory attempt budgets, and the durable refusal of a like the server definitively refused. | `M/library/favorites/` |
| | `PodcastOverlay` | Lays queued podcast changes over every podcast list ([§7.8](#78-making-pending-changes-visible)). | `M/library/podcast/` |
| | `PlayReportOutbox` | Play reports: a `ping` first; a report with an unknown outcome is never repeated. Imports legacy rows. | `M/library/plays/` |
| | `OutboxWorker`, `runOutboxInProcess` | Delivery in a WorkManager job and in the app process. Both skip while offline. | `M/library/outbox/` |
| | `HeldRetryWakeUp`, `HeldRetryWorker` | The one delayed wake-up: probe first, then deliver or postpone. | |
| | `OutboxAuthResume` | Moves `auth` rows back to `pending` ([§7.6](#76-sign-in-pause-and-resume)). | |
| | `PendingChangeRules`, `PendingChangeActions`, `PendingChangesDao` | Count and list pending changes; Retry and Discard them. | |
| | `*Bridge` classes | Adapt the outboxes to Java screens; capture server and epoch at the call. | per feature |
| | `QueuedActionText`, `AttentionPrompts`, `AttentionMessagePresenter` | Saved-change notices; app-wide refusal and conflict messages. | `M/ui/feedback/` |
| Server scope | `ActiveServer` | Process-wide active server id. | `M/library/server/` |
| | `ServerIdentity` | Decides whether an edited server is still the same library. | |
| | `ServerChangeCounter` | Per-server epoch and purge fence (`commitIfCurrent`, `deliverIfCurrent`). | `M/library/sync/` |
| | `LibraryCacheCleaner`, `LibraryMaintenanceDao.purgeServer` | Purge one server's saved data. | |
| | `LibraryRemoteDataSourceFactory` | A client bound to one server, for work that captured that server. | `M/library/remote/` |
| UI state | `SectionAvailability`, `SectionStateLiveData`, `SectionViews`, `ScreenViews` | The screen-state decision and its rendering. | `M/ui/section/` |
| | `ReconnectGate` | Fires once per reconnect, so a screen reloads what failed. | |
| | `RefreshOrigin` | Says who asked for a pass, the user's pull or the app, and with it which offline gate holds it back ([§6.2](#62-a-revalidation-pass)). | `M/library/sync/` |
| | `PullController`, `PullBinding`, `PullPage` | The pull of every screen: its requests, spinner, message bar and empty-page words ([§6.3](#pull-to-refresh)). `FolderPages` gives each folder page its own controller. | `M/viewmodel/`, `M/ui/fragment/` |
| | `TopBarStatusChip`, `OfflineDetailsSheet`, `PendingChangesFragment` | Status chip, problem sheet with "Try again", pending-changes list. | `M/ui/offline/` |
| Media | `DownloadGate`, `DownloadRequirements` | Hold, pause or release downloads from the connection status. | `M/util/` |
| | `DownloaderManager`, `DownloadRetryWork`, `FolderDownloadWorker`, `DownloadArtwork` | Download rows and the Media3 index, bounded retry, copies to a chosen folder, covers. | `M/service/`, `M/util/` |
| | `DynamicMediaSourceFactory` | Picks each item's source: download, streaming cache or network. | `M/util/` |
| | `PlaybackRecovery`, `PlaybackRecoveryPolicy`, `ServerAnswerMeter` | Bounded wait for the server and bounded retries; the policy holds the budgets, the meter reports when the server last answered. | `M/service/`, `M/util/` |
| | `StoredCopyFallback`, `QueueRemapPlan` | Play a stored copy kept under another address; start decision when the app is known offline; re-address stored songs. | `M/service/` |
| | `PlaybackFailureNotices`, `PlaybackFailurePopup` | Publish a failed song; show the message bar with Retry. | `M/service/`, `M/ui/feedback/` |
| | `CarBrowseFallback`, `CarSavedLibrary` | Android Auto browsing offline. | `F/service/`, `F/repository/` |

## 4. Local data

### 4.1 Stores

| Store | Holds | Key | Offline use |
| --- | --- | --- | --- |
| Room: library cache | Albums, artists, songs, Home album lists, album notes, artist info and top songs, genres, playlists and their tracks, server radio stations, saved song lists (Discovery, playlist snapshots), lyrics, sync state. | `server_id` first in every key | Every saved list ([§6.1](#61-read-strategies)). |
| Room: user state | `user_item_state` and the `effective_rating` view, pins, synced playlists, play history (`chronology`, `chronology_play`), saved play queue, recent searches. | `server_id`, except `recent_search` | Ratings, Your top songs, resuming playback. |
| Room: outboxes | `outbox_entry`, `favorite` (likes), `pending_play` (legacy plays). | `server_id`, operation id, revision | Pending changes ([§7](#7-writing-data)). |
| Room: downloads | `download` | `(server_id, id)` | Downloads screen, playback. |
| HTTP cache | OkHttp cache, 10 MiB. Freshness follows the server's headers. | URL without credentials | `only-if-cached` answers, at most 30 days stale ([§6.1](#61-read-strategies)). |
| Artwork cache | Glide disk cache, least recently used, size setting (default 500 MiB). | `cover\|serverId\|id\|size` | Covers seen before or kept with a download. |
| Streaming cache | Media3 `SimpleCache`, least recently used. Size 0 turns it off; radio bypasses it. | Stream key | Songs cached whole play offline. |
| Downloads | Media3 download index with app-storage files, or files in a chosen folder. | Media3 id `<serverId>\|<songId>` | Offline playback ([§8](#8-playback-and-downloads)). |

The schema is `M/database/AppDatabase.java`, version 37. The rules for schema changes are in [ADR-001](decisions/ADR-001-offline-first.md) (001-5).

The two meanings of **rating** are kept apart. `user_item_state` holds the confirmed rating and a `pending_rating`. The `effective_rating` view shows the pending value while one is queued and not refused; otherwise it shows the confirmed one. A server read records ratings under a **confirmation counter** (`RatingConfirmationVersion`, in memory, per server): the read captures it before its request, and every acknowledgement of a rating raises it. An answer whose counter moved meanwhile records no rating, so an older answer never overwrites a newer acknowledgement. No clock takes part, and the next refresh fills what was skipped.

### 4.2 Server ownership

| Event | Library cache, history, lyrics, queue | Pending changes | Downloads |
| --- | --- | --- | --- |
| Switch the active server | Kept. The other server's partition is shown. | Kept. Each server's changes are delivered while it is active. | Kept. Only the active server's are shown and played. |
| Edit only `http`↔`https` (same host, port, path and user). To `http` only after a question. | Kept | Kept, then delivered | Kept. Waiting ones follow. |
| Save the redirect fix ([§5.3](#53-server-conditions-and-sign-in)) with no downloads. With downloads it is asked as a new address (next rows). | Kept | Kept, then delivered | None |
| Edit the address, answered **Same library** (same user name only) | Kept | Kept, then delivered to the new address | Kept. Waiting ones follow. |
| Edit the address answered **Another library**, or the user name of a server with downloads | A new server entry. The edited one keeps everything. | Stay with the edited entry | Stay with the edited entry |
| Edit the user name with no downloads, or the address with no downloads and no waiting changes | Purged | Purged. When changes are waiting, it asks first and names how many. | None |
| Delete the server | Purged | Purged, after a confirmation | Deleted, including files in a chosen folder |

**Saving an edit.** The form compares the stored entry with what was typed and counts its downloads, those waiting for a folder included, and its waiting changes (`ServerEditConfirmation`, `ServerEditCounts`). A count that fails means "there may be some". Nothing is written before the answer; Cancel writes nothing. An address that goes from `https` to `http` is always asked about, and the question says that waiting downloads will use the unencrypted connection. Only that answer lets a waiting download follow to `http`. A new entry is not created when a saved one has the same address and user name.

**The server in use.** When an edit gives it another account or library (another user name, or another address that is not confirmed as the same library), the session ends before the entry is written, as when signing out: playback and remote control stop, and the app signs in to the edited entry again. If that sign-in fails, the server list stays. Unsent changes are discarded only after the question above. A new password or name, a change of only `http`↔`https`, the redirect fix without downloads, a confirmed **Same library**, an edit of another entry and Cancel interrupt nothing.

Signing out asks first when changes are waiting or the server is not online. Waiting changes are kept and sent after the next sign-in. `recent_search` and Android Auto's `session_media_item` are not server-scoped, and a purge leaves them. Android Auto's lists (`session_media_item` and the list in memory, `CarLists`, Full and Play) belong to the server and library they were asked of. They are emptied when the server in use changes, when the entry in use becomes another library and when the playback service releases its players. An answer that arrives after such a change is not kept: a mix or voice answer is then refused, and a mix still being built stops without asking for more or adding to the queue. A selection that carries only an id is played from the newest of these lists that holds it. With none, the request fails, what is playing goes on and the car is told ([Android Auto messages](ANDROID_AUTO_MESSAGES.md)). Limit: an old row whose id the server in use has also listed plays that server's song, because only the id arrives.

A **purge** advances the server's **epoch** (`ServerChangeCounter.beginPurge`/`endPurge`), a counter of how many times its saved data was replaced. It cancels and joins the server's running passes, then deletes the rows. Deliveries and fenced reads capture the epoch before their request and commit only while it is unchanged and no purge is open (`commitIfCurrent`, `deliverIfCurrent`). Which library passes are fenced, and what that leaves open: [§6.2](#62-a-revalidation-pass).

### 4.3 Freshness windows

A list is **fresh** while `now − last success < window`. Nothing happens when a window expires; the next trigger finds the list due (`M/library/sync/SyncPolicy.kt`).

| Resource | Window |
| --- | --- |
| Home album lists (`ALBUM_LIST`), starred items (`STARRED`), Discovery pick | 1 h |
| Album catalogue, artist index, genres, playlists | 12 h |
| Album tracks (`ALBUM_DETAIL`), artist albums (`ARTIST_DETAIL`) | 24 h |
| Continue listening bookmarks (`BOOKMARKS`) | 5 min |
| HTTP cache answers | The server's headers; up to 30 days stale while offline |

## 5. Connectivity and reachability

### 5.1 Offline mode and connection status

A **usable network** is a default network that declares `NET_CAPABILITY_INTERNET`, whether or not Android validated it. **Offline mode** is `no usable network OR active server UNREACHABLE`. `OfflineMode.status` adds detail without changing that formula:

```mermaid
flowchart LR
    N{"Usable network?"} -->|No| NoNet["NoNetwork: offline"]
    N -->|Yes| R{"Server UNREACHABLE?"}
    R -->|Yes| Un["Unreachable with cause: offline"]
    R -->|No| S{"Sign-in flag set?"}
    S -->|Yes| SI["SignInNeeded: online"]
    S -->|No| P{"Server problem?"}
    P -->|Yes| SP["ServerProblem: online"]
    P -->|No| On["Online"]
```

| Network | Usable | Mobile-data notice at launch |
| --- | --- | --- |
| LAN-only Wi-Fi, captive portal, USB tether, Ethernet, VPN | Yes | No |
| Cellular | Yes | Yes, when the "Mobile data notice" setting is on |
| Wi-Fi without `INTERNET`, no network | No | No |

`ConnectivityAgreementTest` pins this table. UI and logic read one definition:
- **Collectors** observe `NetworkGraph.networkSnapshot` or `OfflineMode`. `BaseMediaService` registers no callback of its own.
- **Point readers** call `NetworkGraph.connectivitySnapshot()`: the HTTP-cache rule, the download check, the media-source factory and the launch notice.
- **Known exceptions** are listed in [§10.5](#105-implementation-gaps) (G-05).

WorkManager's `CONNECTED` constraint needs a validated network, so background jobs never run on a LAN-only Wi-Fi. The in-process delivery paths cover that case while the app runs ([§7.3](#73-when-delivery-runs)).

### 5.2 Reachability and evidence

```mermaid
stateDiagram-v2
    [*] --> UNKNOWN
    UNKNOWN --> REACHABLE: any network answer
    UNKNOWN --> UNREACHABLE: connect failure or failed probe
    REACHABLE --> UNREACHABLE: connect failure or failed probe
    UNREACHABLE --> REACHABLE: any network answer
    REACHABLE --> UNKNOWN: active server changes
    UNREACHABLE --> UNKNOWN: active server changes
```

`UNKNOWN` counts as reachable. The state lives in memory, so every process starts `UNKNOWN`.

| Request outcome (active server, Subsonic client) | Effect |
| --- | --- |
| Any HTTP answer from the network, whatever its status | `REACHABLE`. A 2xx clears a recorded gateway error. A 401 sets the sign-in flag. A 502, 503 or 504 without a Subsonic body records a gateway error. |
| Connect-phase failure: refused, unknown host, no route, connect timeout, TLS | `UNREACHABLE`, with the cause |
| Failed probe (a request tagged as a reachability probe) | `UNREACHABLE` |
| Mid-exchange failure: read timeout, reset, cut-off answer | `suspect()`: one `BACKGROUND` probe, at least 30 s after the last, never while `UNREACHABLE` |
| Failure while the device had no network; a cancelled request | Nothing |
| Answer served by the HTTP cache | Nothing: there is no network response, so it never ends offline mode |
| Media, downloads, artwork | Nothing: they use their own HTTP clients without this interceptor |

### 5.3 Server conditions and sign-in

None of these conditions is offline. Each shows in the status chip and the problem sheet.

| Condition | Set by | Cleared by | User sees |
| --- | --- | --- | --- |
| **Sign-in needed** | <ul><li>HTTP 401 on any request</li><li>a ping answered with Subsonic error 40, 41, 42 or 44</li><li>a sync step that fails with `AUTH`</li><li>a write answered 401 or Subsonic 40, 41, 42 or 44</li><li>a download refused with 401 or Subsonic 40, 41, 42 or 44</li></ul> | <ul><li>an accepted sign-in</li><li>a ping answered `ok`</li><li>a successful sync, including a like flush</li><li>a server change (without `signInCleared`)</li></ul> | "Sign in needed · *name*", and a sheet with "Sign in again". |
| **Gateway error** | 502, 503 or 504 without a Subsonic answer: something in front of the server answered. It does not prove that the server did not handle the request ([§7.5](#75-how-an-answer-is-classified)). | Any 2xx from the server. This emits `gatewayCleared`. | A server problem, with "Try again". |
| **Address redirects** | A write answered with a 3xx. Writes never follow redirects. | A confirmed write, a server edit, a server change. A successful read does not clear it, because reads follow redirects. | "The server's address redirects to *scheme://host*", with **Edit server** and no "Try again". |
| `NotSubsonic` | Defined, but never set (G-17) | — | — |

A plain library read answered with error 40 does not set the sign-in flag. The flag describes the active server only.

### 5.4 Pings

A **ping** is the Subsonic `ping` request: the cheapest call that shows whether the server answers. Nothing sends one on a timer. A ping to the active server passes through the reachability interceptor like any request. While the app is in use, ordinary traffic therefore keeps reachability current, and pings cover the moments with no traffic.

The HTTP cache neither answers nor keeps the app's `ping` (`no-cache, no-store`), so without a device network it fails as a network failure. The profile ping is apart: it sends `no-cache` only, its answer is stored, and the profile refresher refuses a stored answer.

Most pings are **probes**:
- they carry the `ReachabilityProbe` tag and probe timeouts;
- a probe that fails in any way marks the server `UNREACHABLE`, even mid-exchange;
- its answer updates the sign-in flag (`PingSignInState`): `ok` clears it, Subsonic error 40, 41, 42 or 44 sets it.

```mermaid
flowchart LR
    FG["Main screen starts"] --> Direct["Foreground ping"]
    Sus["Mid-exchange failure"] --> PN["probeNow: single-flight per profile"]
    Net["Network change while UNREACHABLE"] --> PN
    Wake["Outbox wake-up"] --> PN
    DL["Download retry"] --> PN
    Car["Android Auto, at most every 30 s"] --> PN
    User["Try again, Play while UNREACHABLE"] --> PN
    Prof["Active server set, reconnect"] --> Plain["Profile ping, not a probe"]
    Direct --> IC["ServerReachabilityInterceptor"]
    PN --> IC
    Plain --> IC
    Play["Play report due"] --> IC
    IC -->|"any answer"| Reach["REACHABLE, sign-in flag from a probe's body"]
    IC -->|"probe fails"| Unreach["UNREACHABLE"]
```

**Automatic pings**

| Trigger | Sender | Conditions | Kind | Purpose |
| --- | --- | --- | --- | --- |
| The main screen starts: launch, return to the foreground, rotation | `MainActivity.onStart` → `pingServer` | <ul><li>Signed in.</li><li>Waits while the local-network ("Nearby devices") permission prompt is open, and goes out once it is answered.</li><li>Skipped for a session opened offline while there is no network.</li></ul> | Probe, `BACKGROUND`. Sent directly, not through `probeNow`. | <ul><li>Checks the server whenever the user comes back.</li><li>Verifies a session opened offline ([API client §5](API_CLIENT_ARCHITECTURE.md#5-sign-in-and-credentials)).</li><li>The saved-queue restore at start waits for it, at most the wait setting + 1 s.</li></ul> |
| A request fails mid-exchange: read timeout, reset, cut-off answer | `ServerReachability.suspect`, from the interceptor | Not while `UNREACHABLE`, not while one runs, at most one per 30 s | Probe, `BACKGROUND` | Tells a slow request apart from a server that is down ([§5.2](#52-reachability-and-evidence)). |
| The device regains a usable network, or its default network changes | `ConnectivityMonitor` → `ServerReachability.recheckAfterNetworkChange` | Only while `UNREACHABLE`, or while a session opened offline is unverified. Sent after 1.5 s, if that still holds. | Probe, `BACKGROUND` | Ends offline mode when the new network reaches the server. Nothing is sent while the server is marked reachable ([§10.6](#106-limitations-by-design), S9). |
| The active server is set (process start, sign-in, server switch); a counted reconnect | `ServerProfileRefresher` | 1 s after the change; then one per reconnect while none has succeeded | A plain `ping`, then `getOpenSubsonicExtensions`, both `no-cache`, with the client's normal timeouts. Not a probe. | Fills the server profile ([API client §8](API_CLIENT_ARCHITECTURE.md#8-knowing-the-server)). Updates reachability like ordinary traffic, but never the sign-in flag. A failure keeps the stored profile. |
| A change is waiting out a retry delay | `HeldRetryWakeUp`, in the `outbox-held-retry` job | A row under 8 attempts, or a like's delay | Probe, `BACKGROUND` | Delivers the changes only if the server answers; otherwise postpones them ([§7.4](#74-retry-and-wake-up)). |
| A play report is about to be sent | `PlayReportOutbox` | In a delivery pass, so not while the app is offline | A plain `ping` on the write client's path, with its own 30 s limit. Not a probe. | The report goes only after `ok` ([§7.5](#75-how-an-answer-is-classified)). |
| A download failed and was kept for retry | `DownloadRetryWork`, in the `download-retry` job | At most 6 runs per server per outage | Probe, `BACKGROUND` | Re-sends the failed downloads only if the server answers ([§8.2](#82-downloads)). |
| Android Auto browses a node or searches, and the server is needed | `CarBrowseFallback` (Full and Play) | Device connected and server `UNREACHABLE`; at most one per 30 s | Probe, `BACKGROUND` | Lets the car leave its saved-library mode when the server is back. |

**Pings the user starts**

| Trigger | Kind | Effect |
| --- | --- | --- |
| "Try again" in the problem sheet. It is not shown when there is no network. | Probe, `USER` | Shows "Checking…", then "Still no answer". If the app is online afterwards, it delivers pending changes (`deliverNow`). |
| Play in the player, and Retry on the playback message, while the server is `UNREACHABLE` and the device connected | Probe, `USER`, shared between presses (`PlayServerCheck`) | The play waits at most 1.5 s for it. The play request is then sent once: online, the song is Connecting; still offline, it fails at once ([§8.1](#81-playback)). |
| Sign-in | A ping with a token. Over HTTPS, a second ping with the password when the server refuses tokens. Over plain HTTP, the password is sent only after the user consents. | An accepted sign-in clears the sign-in flag. |
| Server list and server form: on opening (only servers not yet checked, or edited), a pull on the list, "Test connection" | A ping through a client built for that server. Nothing is saved, and nothing is sent without a network or a saved password. | The server's status in the list |

| Rule | Behaviour |
| --- | --- |
| Timeouts | `BACKGROUND` waits `min(2 × "Server response wait", 10)` s. That setting (Settings › Connection, 1–60 s) defaults to 2, so 4 s. `USER` waits 12 s. Both are connect and read timeouts set per request (`ProbeProfile`), so their expiry is recorded as the probe's failure. |
| Single-flight | `probeNow` runs at most one probe per profile:<ul><li>a `BACKGROUND` call joins any probe in flight;</li><li>a `USER` call joins a running `USER` probe, or starts its own, so the user's longer wait is never cut short;</li><li>a server change cancels them.</li></ul> |
| No ping | On a timer, and on a network change while the server is marked reachable. |

### 5.5 What contacts an unreachable server

While the server is marked `UNREACHABLE`, requests go out only for these:
- **Pings:** every ping in [§5.4](#54-pings) except the confirming probe. Each is bounded: one per event, or capped retries.
- **Requests with no offline gate (G-01):**
  - the starred, album and artist detail passes, the playlist page, song lists and album notes;
  - the player's `getSong` and "Now playing";
  - the LAN receiver, and the requests that extend an Android Auto mix already playing.

- **What the user asks for:** the content requests of a pull, and of a **Retry** on an empty screen ([§6.3](#63-refresh-triggers)).

Plain network-only reads send nothing; they are answered from the HTTP cache ([§6.1](#61-read-strategies)).

**Offline mode ends** in three cases:
- any network answer from the active server;
- the device regains a usable network while the server is not marked `UNREACHABLE`;
- a server switch or sign-out resets the state to `UNKNOWN`.

Each end raises the reconnect count once.

## 6. Reading data

### 6.1 Read strategies

| Strategy | Used by | Online | Offline |
| --- | --- | --- | --- |
| **A. Observe Room and revalidate** | Home album lists and starred rows; Library catalogues and samples (albums, artists, genres, playlists); full starred lists; album and artist pages, album notes, artist info and top songs; Home playlists row; Android Auto saved library | Saved rows at once, then a pass if one is due | Saved rows; passes skip, with exceptions (G-01) |
| **B. Snapshot, then request** | Playlist page, server radio stations, Discovery (reused for 1 h) | Saved snapshot, then the request; a success is saved | Saved snapshot |
| **C. HTTP cache only** | `getMusicFolders`, `getIndexes`, `getMusicDirectory`, `getShares`, `getPodcasts`, `getNewestPodcasts`, `getSimilarSongs(2)` | Network, with the server's cache headers | `only-if-cached`, at most 30 days stale, both with no network and with the server `UNREACHABLE` |
| **D. Request with a local stand-in** | Song lists by genre, filter or decade (downloaded songs); Android Auto's genre songs and Podcast (downloads); an artist's "Show all songs" (saved top songs); Search (Room and downloads); an album or artist never fetched (its saved part); Home "Show all" lists (the saved preview); lyrics (saved lyrics) | Server answer, also an empty one | The stand-in. List pages label it `DATA_SAVED_ONLY`, "Showing what's saved on this phone". |
| **E. Computed on the phone** | Your top songs, Flashback decades, Made for you and Best of rows, Downloads, local radio stations, pending changes | Same | Same |
| **F. Network only** | Load queue, share creation, library scan, server-side podcast download, instant mix, continuous play, radio directory | Server | Refused or fails, with an offline text ([§10](#10-applicability-boundaries-and-gaps)) |

Strategy C serves operations with no Room copy. The answer is the same in airplane mode and when only the server is away (`CacheUtil.STORED_READ_OPERATIONS`).

| Request | Used by | Does the HTTP cache answer? | Does it keep the answer? |
| --- | --- | --- | --- |
| Plain GET | Opening and reconnect of strategy C screens; most other reads | Offline as above, and online for a copy the server declared fresh | Yes |
| `no-cache` | Pull, Retry and read after a change of the podcast and share lists; pull of the music folders, song lists and album lists; Discovery's pick; every library pass; the Radio tab | Only without a device network, and the reading code then counts a failure | Yes |
| `no-store` | Checks for a queued change, share writes, `ping`, the podcast download command, the bookmark and play queue reads, the library scan, the song read for playback | Never | No |

So a refreshed strategy C list is the one shown offline, and a refresh that fails is not stored over it; a failed **plain** opening can still replace the copy. Both within the limits of [§10.6](#106-limitations-by-design) and the cache size. The list per operation: [API client §6](API_CLIENT_ARCHITECTURE.md#6-the-http-cache). Probes, media and covers are not answered from the cache while the device has a network. Without one, `no-store` reads and POSTs still go to the network.

A server can forbid storing. Nextcloud Music 3.3.1 does so for `getMusicFolders`, `getIndexes`, `getMusicDirectory`, `getPodcasts`, `getNewestPodcasts`, `getShares`, `getSimilarSongs(2)`, `getRandomSongs`, `getSongsByGenre`, `getAlbumList2` and `search3` (recorded answers in `app/src/test/resources/subsonic/`). The HTTP cache holds nothing for them: the strategy C screens show the offline text. What the app saves itself, such as the album lists on Home, is still there.

Library synchronizers reject HTTP-cache answers (`NotNetworkFresh`), so the HTTP cache never feeds Room and never makes a list "known empty". The Radio tab rejects them too.

### 6.2 A revalidation pass

A **pass** is one attempt to refresh one resource. A **sync key** is `(server, resource, scope)`, where the scope is a music folder, `all`, or an album or artist id.

```mermaid
sequenceDiagram
    participant UI as Screen
    participant Repo as Repository
    participant DB as Room
    participant Co as SyncCoordinator
    participant Sync as Synchronizer
    participant Srv as Server
    UI->>Repo: observe list
    Repo->>DB: observe saved rows
    DB-->>UI: saved rows
    Repo->>Co: ordinary pass for the key
    Note over Co: single-flight, callers of a running key share it
    Co->>Sync: run
    alt offline, fresh, or in cooldown
        Sync-->>Repo: Skipped
    else due
        Sync->>Srv: request
        alt usable answer
            Srv-->>Sync: data
            Sync->>DB: write in a transaction (epoch fence: see below)
            DB-->>UI: updated rows
        else failure
            Sync->>DB: record the error code
            DB-->>UI: same rows, Couldn't update
        end
    end
```

| Rule | Behaviour |
| --- | --- |
| Due | Never synced, or the window has expired ([§4.3](#43-freshness-windows)). |
| Cooldown | 30 s after a failed attempt, an ordinary pass skips. |
| Forced pass | Skips the freshness and cooldown checks; a pull is one, and so are some passes of the app. `RefreshOrigin` decides the offline gate: a pull (`USER`) is held back only without a device network, an `AUTOMATIC` pass, forced or not, while the app is offline. The starred and the album and artist detail passes have no offline gate (G-01). Every pass request asks the server (`no-cache`). A forced call that joins an ordinary pass which then skips runs once more, and so does a pull that joins an automatic pass which ended as offline. |
| Scan token | Album catalogue and artist index passes record success without a full fetch when the server's scan token is unchanged and the last full pass is under 7 days old. A server that is scanning, and forced passes, never skip. |
| Commit fence | Genre and playlist-catalogue passes and the bookmark read write only under the epoch captured before the request ([§4.2](#42-server-ownership)); the artist index does so only for an emptiness inferred from error 70. The album catalogue, album list, artist index, starred, album page and artist page passes otherwise rely on the purge cancelling and joining them. Limit: G-22. |
| Failure | Stored as a classified code in `library_sync_state.last_error`. A retryable failure queues a catch-up job (`CatchUpRouter`). |

#### When an answer replaces saved data

A saved list is replaced or cleared only by a live `ok` answer that says what the list is:

| The answer holds | Effect on the saved list |
| --- | --- |
| The list's container with items | Replaced, unless the list is not whole (below) |
| The container holding nothing: `{}`, or `[]` inside it | The server's own "empty": its scope is cleared |
| No container, or `null` for it; a wrong JSON type; the list sent as `null` ([Gonic's podcast lists](#podcast-and-share-lists) apart); items of which none has an id; artist index groups with no artist that has an id | A failure: saved rows and the last success time stay |

- **Scope:** album lists (catalogue, Home lists, New releases), artist index, album tracks, an artist's albums, starred items, genres, playlists, bookmarks, server radio stations, top songs, artist info and album notes. Artist info and album notes are each one record: the container alone decides. So similar artists without an id are saved with the artist info; only `similarArtist` sent as `null` is a failure.
- **The parser reads `null` like a member left out,** so the app's client records which members an answer held (`JsonMembers`).
- **Entries without an id:** an id is missing or blank. A list of albums, artists, tracks, starred items (each of the three by itself) or top songs in which only some entries have one is **not whole**: it updates and adds what it names and removes nothing, except beyond the size of a full list (20 for a Home list, New releases or saved top songs). Its success is recorded as for a whole list. While a list keeps having such an entry, items deleted on the server stay listed. A station or playlist list fails with any such entry, genres when none has a name. Bookmarks judge entry by entry (below).
- **Bookmarks:** a list in which only some entries have an id merges the good ones, removes only what one of them names at position 0 or without a position, and proves no absence: it confirms no deletion.
- **Play queue (exception):** no `playQueue` member means that no queue is saved.
- **Playlist page:** an answer without tracks is accepted only with a track count of 0 that was sent.

| Case | Rule | Limit |
| --- | --- | --- |
| Album tracks, an artist's albums | None listed clears only if the count (`songCount`, `albumCount`) was sent as 0. Fewer distinct tracks than the album's own count never remove a track of a saved complete list. With no complete list saved, such a list is accepted and counts as a success. | <ul><li>A server that overstates `songCount` keeps a removed track visible.</li><li>An artist's album count is not compared otherwise, because one server's count is wrong.</li></ul> |
| Artist info, top songs, album notes | Only a live `ok` with its container is saved. A missing route or an error answer keeps the saved copy and counts as a failed load. | — |
| Album catalogue pages | <ul><li>The pass ends only at an empty page. The next offset is the number of entries received.</li><li>A page with nothing new fails the pass.</li><li>A page that overlaps an earlier one, or a scan running at the start on a server without a change token: rows are updated, nothing is swept and no success is recorded.</li><li>Cost: ceil(albums / page size) + 1 requests.</li></ul> | <ul><li>That a page after the end is empty was observed on the five servers; it is not documented.</li><li>An album removed on the server between two pages can make the next one be missed on a server without a change token. It returns with the next pass.</li></ul> |
| Artist index, `getArtists` error 70 | Alone it never clears. The app asks the scan status, and unless a scan runs (a failed status does not block), one `getAlbumList2` (`alphabeticalByName`, size 1, offset 0, same folder, same client). The folder's artists are cleared only if that list is explicitly empty, and only while the server's epoch is unchanged. | A policy of the app, inferred from Navidrome 0.64.2, not a guarantee of the protocol. A scan the server does not report, or a server with artists but no albums in the folder, would be read as empty. A user without any library is not tested. |

#### Podcast and share lists

These lists exist only on the server and in the HTTP cache. A load ends in one of three ways (`ListOutcome`); none of them is remembered or says anything about support.

| Outcome | Means | Nothing on screen | End of the pull's part |
| --- | --- | --- | --- |
| A usable list (`{}` is an empty one) | `ok` with its container, the list not sent as `null` (Gonic apart, below) | The empty text | `Success` |
| The server answered without one | Any other live answer: an error, a missing route, no container | "The server didn't send a podcast list." (episodes and shares have their own text) with **Retry**; the Podcast tab also offers **Hide tab** | `NoList` |
| No list read | No connection, only the cache, or an answer that cannot be read | Offline text, or "Couldn't update" with **Retry** | `NoAnswer`, `NoNetwork`, `Error` (unreadable) or `Void` |

- **Gonic sends an empty list of channels, and of newest episodes, as `null`.** In an answer whose `type` is `gonic` that is the empty list: on screen, at the end of a pull, in the HTTP cache, in Android Auto and as proof of a removal ([`ServerPolicies`](API_CLIENT_ARCHITECTURE.md#server-specific-behaviour-lives-in-one-place)). From another server, or without a `type`, it stays no list. So does a channel's `episode` sent as `null`, on Gonic too.
- Content already on screen stays.
- A podcast load without a list can say why (`NoListReason` in `ListOutcome`); the pull's message uses it.
- On the Podcast tab, a list with nothing to show after a failed load or pull offers **Retry** also offline, and says what happened (`PodcastTabViews`).
- Opening and reconnect can take the list from the HTTP cache. Pull, Retry and the read after a change accept only an answer of the server.
- **Android Auto**, Podcast node: the downloaded episodes; with none downloaded, `NO_LIST` shows the phone's sentence in a message row.
- **Instant mix** is apart: a live answer without songs still plays the seed, and with nothing to play says "No similar songs received."

### 6.3 Refresh triggers

| Trigger | Effect |
| --- | --- |
| A list is observed | Ordinary pass |
| Pull to refresh | `ManualRefresh` (has the device a network?), then the content requests of the screen, sent also to a server marked `UNREACHABLE` ([below](#pull-to-refresh)). |
| Reconnect | `ReconnectRevalidator` re-runs the observed keys, except one that a forced pass is reading. `ReconnectGate` reloads a screen's failed sections. Search re-runs the last query when its answer was not the server's. A screen leaves out the reload that its pull covers: it is asking now, or got it since that reconnect. |
| Music folder change | Folder-scoped lists switch partition. Library and Home force their folder lists; offline, the force waits for the reconnect. |
| Active server change | Flows follow `ActiveServer`. The ordinary rules apply. |
| The server accepts a playlist edit | The playlist catalogue is invalidated and forced until a pass that started after the edit's revision succeeds. |
| Background (`library-sync`) | Every 24 h with 6 h flex, battery not low, `CONNECTED` (`UNMETERED` with Wi-Fi only or data saving), on by default, active server only. Steps: likes, starred, album catalogue, artist index, playlists, genres. |
| Retryable background failure (`library-sync-now`) | One catch-up run |

```mermaid
flowchart TD
    Pull["Pull to refresh"] --> Net{"Device has a network?"}
    Net -->|No| Off["Nothing is sent: the screen says so at once"]
    Net -->|Yes| Send["Content requests, also when the server is UNREACHABLE"]
    Send --> Ctl["PullController: spinner at most 3 s, then at most one message"]
```

#### Pull to refresh

The decision is [ADR-005](decisions/ADR-005-refresh.md). Every screen with server content that can be refreshed behaves the same.

| Scope | Screens |
| --- | --- |
| Applies (18) | The Home, Podcasts and Radio tabs; Library; the Albums, Artists, Genres and Playlists catalogues; the album, artist and song lists; the album, artist and playlist pages; a music folder and its subfolders; the podcast catalogue and a channel page |
| Not applicable | The server list of the sign-in screen: its pull checks servers, not content. A list of the phone's own: nothing is sent and nothing is said. Android Auto has no pull |

**Who does what:**
- `PullController` lives in the view model and holds no view. It runs the screen's **parts** (one per content read), decides the spinner and picks the one message.
- `PullBinding` draws the spinner and the **message bar**, the app's bar at the bottom of the screen. This bar has as many lines as its text needs; the app's other Material message bars show two at most. In multi-window mode it also ignores the system's gesture area, because Material 1.10.0 would otherwise place it outside a window that does not start at the top of the screen; the other bars still have that problem.
- `PullPage`, or the screen's own views, put the words in the page when nothing is saved.

| Case | Spinner | Saved content on screen: message bar | Nothing saved: in the page |
| --- | --- | --- | --- |
| Success | Stops with the answer | None | The content, or "No content" |
| No device network. Nothing is sent | Stops at once | "No connection" | The same words |
| Connection refused, or another connect failure | Stops when the parts end, at most 3 s | "Can't reach the server" | The same words |
| Host name not found | As above | "Can't find the server" | The same words |
| Certificate failure | As above | "Can't connect securely to the server" | The same words |
| Connected, but no answer | As above | "The server isn't answering" | The same words |
| Error, unreadable answer or missing list | As above | "Couldn't update" | The same words; Radio and the podcast screens say their own where they have them |
| Still waiting after 3 s | Stops | None. Requests go on | "The server is taking longer than usual" |
| Some parts succeeded, some did not | Stops when all ended, at most 3 s | "Not everything was refreshed" | A bar if the other parts leave content to show |
| Server scanning or changing the library | As above | "The library is being scanned or changed on the server, so the refresh isn't complete. Try again later." No **Try again** | "The library is changing" |
| The user changed a heart, a playlist or a listening position meanwhile, and it held an answer back | As above | "Not everything was refreshed", or "Couldn't update" | "Couldn't update" |
| Server, account, music folder or shown item changed meanwhile | Stops | None | None |

**Rules:**
- **One message** per pull, after its last part ended. Every bar but the scanning one has **Try again**, which asks only the parts that did not succeed. The empty page offers **Retry**, which pulls the whole screen; a podcast section's **Retry** asks that list only.
- **Three seconds** count from the release of the gesture, or from the tap. The spinner starts to hide at 2.7 s. No request is cancelled and no timeout changes, so a result can come later: after the 10 s connect timeout, the 20 s read timeout, or at most 120 s for a whole request. Requests sent one after another add up.
- **A second pull** joins the running one and starts the 3 seconds again. It does not repeat a request that is running.
- **Saved content** stays in every case. What succeeded is shown.
- **Late answers** are applied. An older answer does not replace a newer one on screen, nor in the saved radio stations and playlist songs, and none undoes the user's change. A newer read that is still out, or that failed, does not refuse an older answer (`AnswerOrder`: Home's shares and Flashback, the radio tab, the playlist page, the podcast screens). A playlist page opened again while its pull or its first read runs, after a playlist of the server was changed, drops that answer and reads once more. A late podcast answer that the pull had replaced is shown only if the newer read brought no list, nothing of that list is on screen, and no change or account switch came in between. Exception: the copy in the HTTP cache ([G-21](#105-implementation-gaps)).
- **The user's own change** stays on screen and in the outbox.
- **Waiting changes** are sent once per pull when every part that was asked got an answer without an error.
- **Leaving the screen** (another destination or tab) drops the message; answers are still applied. A rotation or the background is not leaving: an unseen bar shows again.
- **The network returns:** "No connection" goes, in the bar and in the page. Nothing else is said or asked by the pull.
- **Flashback** on Home sends nothing when the saved albums give the years.
- **Automatic refreshes** (opening, reconnect, return to the screen) show no bar. The states of [§6.4](#64-screen-states) speak for them.

### 6.4 Screen states

Sections and screens use one decision (`SectionAvailability.decide`, wrapped by `SectionStateLiveData`). Empty sections are never hidden.

```mermaid
flowchart TD
    Start{"Items to show?"} -->|Yes| F{"Online and last load failed?"}
    F -->|Yes| DWN["DATA_WITH_NOTICE: items and Couldn't update"]
    F -->|No| D["DATA: items"]
    Start -->|No| O{"Offline?"}
    O -->|Yes| K{"Known empty?"}
    K -->|Yes| E["EMPTY: No content"]
    K -->|No| UO["UNAVAILABLE_OFFLINE: nothing saved yet"]
    O -->|No| L{"Load finished?"}
    L -->|No| LO["LOADING"]
    L -->|Yes| FF{"Failed?"}
    FF -->|Yes| NO["NOTICE_ONLY: Couldn't update"]
    FF -->|No| E
```

The offline text is "You're offline, and nothing is saved on your device yet". Offline items need no second notice, because the chip already says offline.

A screen with nothing saved also shows the pull's result and **Retry** in that place ([§6.3](#pull-to-refresh)).

`DATA_SAVED_ONLY` is chosen by a screen, never by the decision: it shows a saved part of the content with its own line. `SectionStateLiveData.local` is for content read only from the phone, such as Your top songs and the pending list; it never shows the offline text. An empty saved list counts as `LOADING` until a load finishes, so "No content" never flashes. A screen with its own progress view passes `ownsLoading`.

A list is **known empty** when its last server answer was empty:

| Source | Lists | Survives restart |
| --- | --- | --- |
| Saved sync state: settled, not failed, no rows | Home's 5 starred and 4 album-list sections; the starred artists page | Yes |
| Catalogue rule: `lastSuccessAt` set, no rows, last load not failed | Library playlists and genres, the genre and playlist catalogues, the genre filter, Home playlists row | Yes |
| In-memory flag, set only by a network answer (`HomeViewModel.bookmarksAnswered` for Continue listening) | Continue listening, podcast lists | No |
| None | Every other list. Offline with nothing saved, it shows the offline text. | — |

## 7. Writing data

### 7.1 Change paths

```mermaid
flowchart LR
    Act["User change"] --> K{"Kind"}
    K -->|Like or unlike| Fav[("favorite: latest per item")]
    K -->|Playlist change| PL[("outbox_entry: playlist kinds")]
    K -->|"Rating, bookmark, share, podcast, radio, play, queue"| Gen[("outbox_entry: generic kinds")]
    K -->|"Share link, scan, server podcast download, Now playing"| Direct["Direct request"]
    K -->|"Pin, local station, download, setting"| Local[("Phone only")]
    Fav --> FP["FavoriteOutboxProcessor"]
    PL --> PP["PlaylistMetadataOutbox pass"]
    Gen --> GP["OutboxProcessor and handler"]
    FP --> Srv[("Server that owns the change")]
    PP --> Srv
    GP --> Srv
    Direct --> Srv
```

| Outbox | Table | Kinds | Pass | Ordering and coalescing |
| --- | --- | --- | --- | --- |
| Generic | `outbox_entry` | Rating; bookmark position and deletion; share edit and revoke; podcast add, channel and episode removal; radio create, edit and delete; play report; play-queue snapshot | `OutboxProcessor`, with one `OutboxHandler` per kind | FIFO per ordering key. A row that is not delivered blocks later rows with its key. |
| Playlist | `outbox_entry` | Create, delete, name and visibility, tracks | `PlaylistMetadataOutbox`'s own loop | Per playlist. A temporary id must resolve before dependent edits. Deletion supersedes edits. |
| Likes | `favorite` | Star, unstar | `FavoriteOutboxProcessor` | Latest intent per item. No `auth` state. A definitive refusal is kept on the row (`refusal_code`), and the row is no longer sent by itself. |
| Legacy plays | `pending_play` | Plays queued by older versions | Imported into the generic outbox, in process (`LibraryGraph.requestPlayFlush`) | — |

Each enqueue saves the change and its visible **projection** (a pending rating, a filled heart, playlist tracks) in one transaction. A change is delivered only to the server on which it was made, while that server is active. ViewModels never flush outboxes.

### 7.2 Row lifecycle (generic and playlist outboxes)

```mermaid
stateDiagram-v2
    [*] --> pending: saved with a new revision
    pending --> sending: claim
    retry --> sending: delay over
    sending --> confirmed: Confirmed
    sending --> retry: Retryable
    sending --> auth: AuthenticationRequired
    sending --> refused: Refused
    sending --> uncertain: Uncertain or timeout
    uncertain --> confirmed: fresh read establishes it
    uncertain --> retry: fresh read says send again
    auth --> pending: sign-in cleared or process start
    refused --> pending: user Retry
    uncertain --> pending: user Retry
    confirmed --> [*]: row deleted
```

- **Process death:** a row found in `sending` at the start of a pass becomes `uncertain`. The process may have died after dispatch, and the row is never replayed blindly. The one exception is a radio create that was never dispatched ([§7.7](#77-fences-and-guarantees)): it goes back to `pending` and is sent normally.
- **`sending`** is set by the claim, for a reconcile as well as for a send, so a row being reconciled cannot be discarded.
- **Feature states:** features may map a refusal to their own state, such as `conflict`. Refused and conflict rows stay visible and are never retried automatically.
- **Discard:** removes a row in any state except `sending`, and reverts its projection. A playlist row whose request or reconciliation is out right now counts as `sending` for Discard, Retry and Drop-missing, so they answer at once, without effect ([§7.7](#77-fences-and-guarantees)).
- **Likes** do not use this lifecycle. A like is a `favorite` row that is sent, deleted when confirmed, or, after a definitive refusal, kept as refused ([§7.5](#75-how-an-answer-is-classified)).

### 7.3 When delivery runs

| Engine | Where | Constraint |
| --- | --- | --- |
| In-process: `requestOutboxWork` runs the playlist pass and `runOutboxInProcess`; the like flush | App process | None, so it works on a LAN-only Wi-Fi |
| `favorite-outbox` and `outbox-held-retry` | WorkManager ([background jobs](#background-jobs)) | `CONNECTED`, a validated network |

**Offline gate:** every pass returns before sending while `OfflineMode.current()` is true. It counts no attempt and arms no wake-up. A change made away from the server therefore starts no chain of failing writes.

| Trigger | Delivery | Backed-off rows made due | Likes' attempt budget |
| --- | --- | --- | --- |
| A change is saved | `requestOutboxWork` | No | — |
| Process start, active server selected | Outbox, likes, plays. At process start, `auth` rows are also resumed. | No: a row goes out only if its delay has passed | — |
| **Counted reconnect** | `deliverOnReconnect`: outbox, likes, plays, then downloads | Yes | Reset |
| "Try again" answered, pull answered, redirect fix saved | `deliverNow`: the same, without downloads | Yes | Reset |
| `gatewayCleared` (at most once per 5 min per server) | Same as `deliverNow` | Yes | Kept, so a proxy that fails only writes cannot restart them |
| Sign-in cleared or accepted | `auth` rows back to `pending`, then delivery | — | — |
| Wake-up | Probe, then delivery or postponement ([§7.4](#74-retry-and-wake-up)) | No | — |
| Playlist Undo window ends | `requestOutboxWork` | — | — |
| 3 s without another edit of the play queue ([§7.10](#710-the-saved-play-queue)) | `requestOutboxWork` | — | — |

These triggers request attempts; they do not guarantee delivery. Nothing polls to learn that a long gateway error has cleared.

- **`favorite-outbox`** runs one worker at a time (`KEEP`). A request that arrives during a run makes the running worker go round again, within a bounded number of passes. The job repeats at most three times after its first run; on the fourth run a retry maps to success, and the waiting rows are left to the next trigger.
- **`outbox-held-retry`** has its own unique name, so it never waits under the `KEEP` of `favorite-outbox`.
- **The offline gate** reads `OfflineMode` when the work runs, never at app start.
- **`gatewayCleared`** goes to `FavoriteOutboxProcessor.onGatewayCleared`, which keeps the likes' attempt counts. A like below its cap is due at once; an exhausted like is sent once (`sendOnce`) and keeps its count. So the wake-up's own ping, answered with a 2xx, cannot restart the attempts of a like whose writes alone get a gateway error.
- **A 502, 503, 504, 429 or redirect** never takes the app offline, so no counted reconnect follows them. `gatewayCleared` covers the gateway case.

#### Background jobs

All WorkManager jobs, the library refresh and downloads included. The first five carry the tag `library-sync` (`SyncScheduler.kt`).

| Unique name | Worker | Policy, network | Requested by |
| --- | --- | --- | --- |
| `library-sync` | `LibrarySyncWorker` | Periodic 24 h (6 h flex), `UPDATE`; `CONNECTED`, or `UNMETERED` with Wi-Fi only or data saving; battery not low | `BackgroundSyncController`, which also cancels it |
| `library-sync-now` | `LibrarySyncWorker` | One catch-up run, `KEEP`; same network type | `CatchUpRouter`, after a retryable sync failure; cancelled by `BackgroundSyncController` |
| `favorite-outbox` | `OutboxWorker`: likes, then the generic pass, then the playlist pass | `KEEP`, at most 3 retries; `CONNECTED` | The outbox triggers (`LibraryGraph`) and `CatchUpRouter` |
| `play-outbox` | `PlayOutboxWorker`: only imports plays queued by old versions | `KEEP`; `CONNECTED` | `CatchUpRouter` and `PlayFlushWork` can, but no current code path reaches either; the import runs in process (`LibraryGraph.requestPlayFlush`) |
| `outbox-held-retry` | `HeldRetryWorker` | `REPLACE`, one delayed wake-up; `CONNECTED` | The end of an outbox pass or a like flush (`LibraryGraph`) |
| `folder-download:<serverId>\|<songId>`, one per song, tag `folder-download` | `FolderDownloadWorker` | `KEEP` (`REPLACE` when a waiting one is rescheduled); no network constraint while a network exists, else `CONNECTED`, or `UNMETERED` with Wi-Fi only | `FolderDownloads` |
| `download-retry` | `DownloadRetryWorker` | `KEEP`; no network constraint | `DownloadRetryWork` |

### 7.4 Retry and wake-up

| Attempt that failed | 1 | 2 | 3 | 4 | 5 | 6+ |
| --- | --- | --- | --- | --- | --- | --- |
| Next try after | 30 s | 1 min | 2 min | 4 min | 8 min | 15 min |

```mermaid
flowchart TD
    Pass["End of a generic pass or a like flush"] --> Calc{"Earliest of: retry row under 8 attempts, like delay"}
    Calc -->|None| Cancel["Cancel outbox-held-retry"]
    Calc -->|A time| Arm["Arm outbox-held-retry, at least 30 s away"]
    Arm --> Wake["Wake-up: one BACKGROUND probe"]
    Wake -->|Answered| Deliver["Request outbox work and like flush"]
    Wake -->|No answer| Postpone["Due rows and likes count an attempt and back off"]
    Postpone --> Calc
    Deliver --> Pass
```

- **Rows:** the wake-up covers about 45 minutes of retries (8 attempts). After that, a row waits in the list for a trigger in the [§7.3](#73-when-delivery-runs) table.
- **Likes:** 8 attempts for every answer that leaves the result unknown, 429 included; such an answer also ends the pass, so later likes wait. A conclusive refusal, error 60 included, is not retried: it is kept as refused ([§7.5](#75-how-an-answer-is-classified)). Their budgets are in memory. They reset at process start and on the triggers marked "Reset" in [§7.3](#73-when-delivery-runs).
- **No wake-up time:** an uncertain row, a like with no row, or one already past due.
- **Playlist rows** under 8 attempts count when the next wake-up is worked out. An unanswered wake-up does not postpone them or count an attempt (G-07).

### 7.5 How an answer is classified

`OutboxWriteClient.classify` maps every answer (`ApiOutcome`, see [API client §7](API_CLIENT_ARCHITECTURE.md#7-what-an-answer-means)) to a `WriteResult`. A **specific code** (10, 20, 30, 40 to 44, 50, 60, 70) wins over the HTTP status; error 0 and unlisted codes are not specific. The radio reader of raw answers agrees. The left column is a read made before a write (`classifyPreRead`): nothing was sent yet.

| Answer | Before the write | After it was sent |
| --- | --- | --- |
| `ok` | — | `Confirmed` |
| 401; error 40, 41, 42, 44 | `AuthenticationRequired` | `AuthenticationRequired` |
| Error 10, 20, 30, 43, 50, 60, under any status | `Refused` | `Refused` |
| 403 without a specific code; 413 and other 4xx | `Refused` | `Refused` |
| 404, 410, 501 without a specific code; error 0 with any wording | `Retryable` | `Uncertain` |
| 408, other 5xx, lost connection, malformed answer | `Retryable` | `Uncertain` |
| 429, 421, 425, not dispatched | `Retryable` | `Retryable`: not processed |
| 3xx (`REDIRECT`; `HTTP_303` for a 303), and the server problem "address redirects" | `Retryable` | `Retryable` |
| 502, 503, 504 without a Subsonic body | `Retryable` | `Retryable` |
| Error 70 | per kind | per kind (below) |

- A 403 is a refusal, not a request to sign in. Error 43 (several sign-in methods sent) is a fault of the request that no sign-in cures. Errors 41 and 42 ask for a sign-in because the sign-in screen offers its method fallback.
- **One request per attempt.** The client repeats nothing by itself; a repeat it wanted after a 421 is blocked, and the row waits.
- **`Uncertain` is never sent again blindly.** New playlists, playlist tracks, play reports, new podcast channels and new stations: never. Others: after a fresh read, or within the retry budget where the write sets a value (likes, ratings, positions).

Features refine these results:

- **Writes that must not be repeated** (a new playlist, a play report): a 303, or a 502, 503 or 504 without a Subsonic body, is `Uncertain` (`forUnrepeatableWrite`). A new playlist then becomes `conflict`; the person chooses a same-name candidate or discards. A share edit uses the same rule to decide whether it must read before it writes.
- **Play report:** the app first sends `ping` on the write client's network-only path, with its own 30 s limit. Only `ok` lets the report go; a sign-in answer moves the row to `auth`; anything else is `Retryable`, so a server that is down costs no play. The row notes whether the report was sent: saved before the request, taken back by a sign-in answer or one that proves it was not handled. A process that ends during the `ping` leaves the play to be sent; one that ends later leaves it `uncertain`.
- **Likes:** every `Refused` answer is a definitive refusal: the row is kept with the reason, never sent again by itself, and the display returns to the confirmed state. A sign-in answer stops the pass and counts no attempt. An unknown answer stops the pass and counts against the [budget](#74-retry-and-wake-up), which never turns into a refusal. Error 70 removes the row.
- **Podcast add:** a 502 or 504 without a Subsonic body is `Uncertain` and reconciled by a fresh channel list. After a 303 or 503 it is sent again (a known deviation from 003-1; a duplicate is possible). A refused podcast change keeps its reason, is listed as "Not accepted by the server", and the podcast tab says "The server refused the change".
- **Error 70 on a removal:** a share revoke, channel or episode removal is done only when a complete fresh list shows the item absent (an episode with status `deleted` is absent). Listed: `Refused`. No usable list: `Uncertain`. A bookmark deletion likewise needs a complete list without the item, else it is `Refused`.
- **Radio:** a sent new station answered with 403 is `uncertain`, so it offers no "Keep on this device" and is not resent; so is every waiting answer that does not prove the request was not handled (429 included). A refused list read refuses only a change that has not arrived, and it says that nothing was sent only if no request of the change was sent. The delivery read is mapped in [S10](#s10-a-radio-change-and-an-unclear-server-answer).
- **Playlists:** uncertain create and track writes become `conflict`. An edit that would set the visibility waits in `conflict_visibility`, with nothing written ([visibility](#the-visibility-of-a-playlist)). A read that fails before the write of an edit, a time-out included, leaves the row in `retry`. In the reconcile of a name or visibility change, a fresh read answered with error 70 refuses the change and marks the playlist missing. Any other unclear answer keeps the row `uncertain`.
- **A refused or failed read never settles a write that may have arrived** (queue save, station edit, station deletion), also when it waits again after a sign-in or the person's Retry, or after a 303, or a 502, 503 or 504 without a Subsonic body:
  - *Refused read:* the row becomes, or stays, `uncertain`, with no timed wake-up; the server is read again at the next [delivery trigger](#73-when-delivery-runs).
  - *Failed read* (no connection, a server error, a 404): a waiting row is `retry` with its timed attempts, like any change; an `uncertain` one stays `uncertain`.
  - A sign-in answer moves the row to `auth`. A change that the server did not carry out (never sent, answered "sign in", refused, or not handled) follows the answer to the read. A row saved by an older version does not say what was sent, and counts as possibly arrived.
  - Limit: a playlist track change that waits again after a 303, or a 502, 503 or 504 without a Subsonic body, can still be ended as `refused` by a refused read, although it may have arrived (seen in a test).

### 7.6 Sign-in pause and resume

```mermaid
sequenceDiagram
    participant P as Outbox pass
    participant RS as ServerReachability
    participant UI as Chip and sheet
    participant AR as OutboxAuthResume
    P->>P: write answered 401 or 40, 41, 42, 44, row to auth
    P->>RS: sign-in flag set
    RS-->>UI: Sign in needed, Sign in again
    Note over RS: an accepted sign-in, a ping answered ok, or a successful sync clears the flag
    RS->>AR: signInCleared(serverId)
    AR->>P: auth rows to pending, request delivery
    alt server accepts
        P->>P: Confirmed
    else refused again
        P->>P: back to auth, flag set again, no loop
    end
```

The process-start resume also runs once for the active server. Likes and legacy plays have no `auth` state: a like that is answered with a sign-in error stays queued, and the cleared flag sends it with the legacy plays. Rows of other servers are untouched.

### 7.7 Fences and guarantees

- **Revision:** each enqueue or replacement gets a new UUID revision. An acknowledgement or a state change applies only to the exact revision it was sent for, so a late answer to an old version cannot clear a newer one.
- **Epoch:** a delivery commits only under the epoch captured at its claim ([§4.2](#42-server-ownership)). The playlist outbox and likes follow the same rule.
- **Three steps, no lock across the network.** The generic outbox delivers a row in three steps. Local saves, cache writes and purges never wait for a delivery.

```mermaid
sequenceDiagram
    participant P as OutboxProcessor
    participant S as OutboxStore
    participant Srv as Server
    P->>S: claim (short, under the commit fence)
    Note over S: re-read the row, capture client and credentials, mark sending
    P->>Srv: send, no lock, no transaction (captured client, epoch checked at each request)
    Srv-->>P: answer
    P->>S: commit (short, under the commit fence)
    Note over S: epoch changed: discard the answer. Otherwise revision-conditional result
```

| Step | Rule |
| --- | --- |
| Claim | Refused when the row was replaced, is not waiting, its server is gone or the epoch changed. |
| Send | Every request of the operation, preliminary and reconcile reads included, uses the captured client and starts only while the epoch holds. A server or account edit meanwhile therefore sends nothing to the new identity. |
| Commit | The answer is discarded on an epoch change. A result applies to the exact revision sent. A reconcile that establishes nothing returns the row to `uncertain`. A refusal to sign in, from credentials replaced meanwhile, returns the row to `pending`. |
| Side effects | Operation records and other server-scoped effects of an answer are written only while the epoch holds. |

**A row replaced while it is sending** (the person edits it during the send):

| Kind | Rule |
| --- | --- |
| Value kinds (rating, bookmark, share) | The latest intent wins. The older answer applies nothing to the newer row and records nothing of its own (only the write client's epoch-checked side effects still run). The value kinds have no step for a confirmed answer to a replaced row. |
| Podcast add, channel or episode removal | Not replaced while queued: tapping again on a row that is `pending`, `retry`, `sending` or `uncertain` is accepted as already queued and changes nothing. Only a `refused` or `auth` row is replaced, by a new `pending` revision. |
| Play queue, radio edit | The confirmed predecessor becomes the baseline of the newer row (`confirmedAfterReplacement`). |
| Radio create | The row carries a dispatch marker. An unsent create is merged with an edit or dropped by a delete. A create that is being sent or unconfirmed is reconciled and never resent blindly. A missing marker (older version) is never taken as proof of "not sent": no **Keep on this device** because of a later server problem. An older version's create that was sent and is not `retry` or `refused` (so also one from 4.33.0 waiting for sign-in) is looked for in a fresh list, not sent again. A unique confirmed match produces an automatic follow-up for a newer edit or delete; with none or several matches nothing is automatic. Limits: an older create in `retry` or `refused` is sent again; one never created shows **Not confirmed** if held after a plain HTTP 401, or if 4.33.0 never got its request out and the next list read is answered "sign in"; an unreleased build between 4.33.0 and this rule that already marked its rows can send one again after a 403. |

- **Not delivered by the outbox:** a podcast list or newest-episode refresh, and **Use this match** for a radio station, read the server with no lock (bounded at 110 s). They record and deliver only while the epoch holds.
- **Playlist outbox: claim, send, commit.** Its pass follows the same three steps. The per-playlist lock covers only the short claim check and the short commit, never a request; whole passes are serialized by a pass mutex that no user action takes. **Use server version**, **Apply my edit** and the candidate adoption read the server with no lock too, and their commits check the exact row and revision. A person's **Discard**, **Retry** and **Drop missing** on a row whose request or reconciliation is out right now answer at once without effect (the app says it couldn't discard or resend the change; the row stays and is delivered), and **Undo** of a deletion that is being sent is refused. Nothing waits for the 110 s request.
- **A refused playlist rename** is not the playlist's name either: the list and the page show the last confirmed name, and Retry makes the rename effective again. A later rename or visibility edit never carries it. A rename that waits for the user's choice about the visibility keeps showing the new name.
- **A refused playlist visibility** is not the playlist's visibility: it is not shown as the effective one, not overlaid on the server's value, and never carried by a later edit: a rename or a song change names no visibility of its own. The row stays listed with Retry and Discard. Retry makes it effective again; Discard re-bases the changes queued after it. A playlist page refresh that answers an empty list while track changes are queued keeps the list on screen until the queued projection arrives.
- **Screens that wait for an answer** (the radio editor's Save, a rating control) are always answered: with the result while the server and epoch are the ones captured, and with a failure when they changed, so the screen is never left waiting.
- **A play queue answer without a position.** The position is optional in the answer. When the server's queue is compared with the one the phone sends, a missing position counts as 0: with the same songs, order and current song, it matches an expected 0 and no other position. The answer is parsed and stored as it is.
- **Loading the play queue** captures the active server and its epoch with the request. The answer of a server that was left, or whose library was replaced, is dropped and the load reports a failure.
- **A purge closes the server's gate first.** A fenced write cannot commit while it is open, whatever epoch it captured. Unfenced library passes are outside this ([G-22](#105-implementation-gaps)).
- **Radio station-list reads** cannot undo a change acknowledged meanwhile. Every writer of the radio cache bumps a per-server counter (`RadioRevision`). A read that crossed a bump is not written and is repeated once. Of two reads that overlap, the older answer is not written over the newer one (`RadioRevision.order`); the screen that asked gets the saved list. The saved songs of a playlist follow the same order (`PlaylistRevision.order`).
- **Resume positions** are saved on the phone at once, in a local-only order per server, never behind a bookmark read. A local save does not invalidate a bookmark read in flight; acknowledgements, completions, deletions and the acknowledgement of a bookmark deletion do. Clearing a resume point is durable when it returns, so a finished item that has no bookmark does not come back after a process kill. A bookmark deletion the server refused no longer hides its bookmark. Only the session's current player saves a resume point ([§8.1](#81-playback)).
- **Share edits** keep, beside the wanted value, the server's value before the edit and the values of replaced edits. An edit that may have reached the server is written again only after a fresh complete share list, read in the same step:

| The list shows | Result |
| --- | --- |
| The wanted value | Done |
| The value before, or a replaced edit's | Sent once more |
| Another value | **Conflict** ("Changed on the server"), or **unresolved** when the value before is not known. Nothing is written |
| No such share | Refused |
| No usable list | Stays unconfirmed, nothing sent |

  **Retry** means "apply my edit": the value last seen becomes acceptable and the list is read again before the write. **Discard** keeps the server's. A provably unsent edit is written directly. Ampache keeps whole days, so there an expiry less than a day apart counts as equal (`ServerPolicies`). Another device can still write between the read and the write.
- **No exactly-once delivery:** a reply can be lost after the server acted. Cithara cannot prove what happened, so a fresh read decides where one can; otherwise the row stays `uncertain` for the user.

| Operation | Outbox | Safe to repeat | After an uncertain answer | Conflict handling | Retry in list |
| --- | --- | --- | --- | --- | --- |
| Like, unlike | Likes | Yes | Sent again while the budget lasts | Latest intent per item wins. A definitive refusal is kept as "Not accepted": no automatic retry, the heart returns to the last confirmed state. A newer like of the item supersedes it. | After a refusal |
| Rating | Generic | Yes | Sent again | A refusal shows the confirmed value. A server read never overwrites a rating acknowledged after it started. A zero is refused before sending on servers that cannot clear ratings. | Yes |
| Bookmark position, deletion | Generic | Yes | Sent again; error 70 on delete is checked by a read | A newer listening session supersedes a deletion | Yes |
| Play report | Generic | No | Never repeated: the row stays `uncertain` until the person discards it | — | No |
| Play-queue snapshot | Generic | Guarded | Fresh read, compare, send | The server queue changed independently → **Keep this device** / **Keep server copy**. A first sync with no baseline uploads the phone's queue. | Yes |
| Share edit, revoke | Generic | Yes | Fresh complete list | A revoke supersedes an unsent edit. An edit that differs on the server is a conflict or unresolved (above). | Yes |
| Podcast add | Generic | No | Confirmed only by exactly one matching feed URL in a fresh complete list; otherwise it stays unresolved. A 502 or 504 with no Subsonic body counts as uncertain here, never as a retry | Shown at once as a channel "waiting to sync" | No |
| Podcast channel or episode removal | Generic | Yes (70: the list decides) | Fresh read | A channel removal supersedes its episodes' removals. The item is hidden at once. | Yes |
| Radio create | Generic | No | Never resent blindly, once dispatched: **Use this match** / **Keep waiting**. **Keep on this device** only while no attempt can have created the station ([S10](#s10-a-radio-change-and-an-unclear-server-answer)). A create never dispatched is sent normally | Dependent edits wait for it | No |
| Radio edit, delete | Generic | Checked | Fresh read, compare | Changed on the server → card with **Discard my edit** | Yes, not after a conflict |
| Playlist create | Playlist | No | `conflict` | Temporary id; review of a same-name candidate | No |
| Playlist name, visibility | Playlist | Yes | Fresh read | The last name wins, without a comparison; the [visibility](#the-visibility-of-a-playlist) is decided before the write. After an uncertain answer: **Use server version** / **Apply my edit**. A page load and a rename keep a queued visibility change that still stands; a refused rename or visibility is never resent by itself. A fresh read answered with error 70 refuses the change and marks the playlist missing. | Yes |
| Playlist tracks | Playlist | No | `conflict` | A fresh complete read before the write. An unambiguous removal is rebased over tracks appended on the server; otherwise the user resolves it. With no saved list, an addition is applied to the list that this read shows; any other change waits for the user at once. The same read decides about the [visibility](#the-visibility-of-a-playlist). | No |
| Playlist delete | Playlist | Yes | A fresh read confirms error 70 | Supersedes edits. **Undo** while not sent. A playlist deleted on the server → **Discard changes**. | Yes |

#### The visibility of a playlist

The app changes it only as the user says ([ADR-003](decisions/ADR-003-outcomes-and-answers.md); BS-000-405, -713 and -740 of the [specifications](../testing/specifications/other-decisions.md)). The user says so in two places: the switch "Mark the playlist as public" when songs are added, and the choice below.

**One decision before every write.** `decidePlaylistWrite` (`M/library/playlist/PlaylistVisibility.kt`) compares the visibility just read with what the edit names, what the phone knew when the edit was saved, and the user's choice. It sends with or without `public`, writes nothing and asks, or has nothing left to write. The one write without a read is a rename without a choice, when the stored server type says the server keeps the visibility.

**What the server does with a write** is a `PlaylistWritePolicy` in `ServerPolicies`, taken from the `type` of the answer just read. It was measured on the test servers on 2026-12-31: Navidrome 0.64.2, Gonic 0.23.0, LMS 3.82.0, Nextcloud Music 3.3.1, Ampache 8.4.0.

| Policy | Server | Edit that names no visibility | Whole song list written again (new order, Undo) |
| --- | --- | --- | --- |
| `KEEPS` | Navidrome, Gonic, LMS | Sent without `public` | Sent |
| `KEEPS_AND_IGNORES` | Nextcloud Music (ignores `public`, so it is never asked) | Sent without `public` | Sent |
| `SETS` | Ampache, named by the answer: an update makes private, a replacement public | Sent without `public` only if the read says private; else asks. The removal of the first song counts as a replacement | Asks |
| `SETS_UNPROVEN` | An answer without a type, "ampache" stored | As `SETS`, but always asks | Asks |
| `UNKNOWN` | Any other server, or no type | Asks if the read says public; else sent without `public` | Asks |

- **An edit that names a visibility** (the switch) is sent when the server has that value already, or still has the value the phone knew. Otherwise it asks.
- A missing `public` flag means private on Navidrome and Gonic, and "not known" elsewhere.
- `public=false` is left out only where the answer just read names Ampache, where an update without `public` makes the playlist private, as one with `public=false` does: everywhere else it is sent.

**The question and the choice.** The row waits in `conflict_visibility`. The card says why; for an edit that names no visibility on `UNKNOWN` it says: "Cithara cannot guarantee that this change will preserve the playlist's current visibility. Choose how to proceed." The playlist page offers **Apply and make private**, **Apply and make public** and **Use server version**, and confirms before a playlist that is not shown as public becomes public.

| Subject | Rule |
| --- | --- |
| Covers | The waiting row and the renames, visibility and song changes queued behind it, as the card showed them. If they changed meanwhile, nothing is stored |
| Storing | One local transaction, also offline. **Apply and make private** is not offered when the group writes a whole list on a server that does not keep the visibility |
| Stored | In the payload of the rows, with no schema change: the choice, whether it was made for every change, the visibility expected on the server, and for a waiting row what the card shows |
| Replacement chosen "public", server not public | First `updatePlaylist` with `public=true` alone, after all checks of the songs; after a new read, the replacement |
| "Private" counts as done | Chosen, or named by the edit: only when a read after the write shows the playlist as private. Still public: the name or songs have arrived and are not sent again, what is left is a waiting change of the visibility alone, and the app asks again. Not readable: that change is "Not confirmed" (`uncertain`), and a later read settles it. No read where the write named no visibility on `KEEPS` and the read before said private, and none on Nextcloud Music |
| The app's own writes | A confirmed write, or read, that shows the chosen value makes the rows of the choice expect it, so the app does not ask about itself |
| Another value on the server, or none after one was stated | Nothing is written; the app asks again. On `KEEPS` an edit that names no visibility is not asked about |
| The choice ends | Refusal; Retry; **Apply my edit**; a write answered 303, 502, 503 or 504; an unknown outcome (a rename keeps it only to compare) |
| Unknown outcome | Nothing behind it is sent (002-7) |

**Limits**

- The protocol has no condition on a write: a change on the server between the read and the write can be overwritten.
- On Ampache, a playlist read as private and made public at that moment by another client is private again.
- A change made elsewhere after the choice cannot be seen while no answer from the question on has stated the playlist's visibility, as on a server that never states it or one that states only "public". Edits applied as public can then make the playlist public again: an accepted risk of [ADR-003](decisions/ADR-003-outcomes-and-answers.md#not-invariants), for the edits of that choice only.
- The policy comes from the type in the answer just read; only a plain rename trusts the stored type. If the server behind the address has become an Ampache since, the rename can make a public playlist private, never a private one public.
- If the process ends during the read before a rename, the rename can show as "Not confirmed".

### 7.8 Making pending changes visible

| Surface | Content | Code |
| --- | --- | --- |
| The item itself | Heart, stars (`effective_rating`), playlist pending label, share and station drafts. Queued podcast changes are laid over every podcast list (`PodcastOverlay`): a queued removal hides the channel or episode, a queued addition shows a channel "waiting to sync" that has no page or menu until it is delivered. This holds through refreshes, restarts and late answers. A refused podcast change overlays nothing. | Projections |
| Notice when saved | Likes, ratings, playlists (`QueuedActionText.choose`): <ul><li>online: the success text, or nothing for likes and ratings;</li><li>offline or server problem: "saved on this device…";</li><li>sign-in needed: "…after you sign in again".</li></ul> An online playlist edit that will probably wait for the [visibility choice](#the-visibility-of-a-playlist) says that the app may ask (`PlaylistEditText`, told from the stored server type and the known visibility). Shares, podcasts and radio always use the pending text (G-12). | `M/ui/feedback/` |
| Count | "Changes waiting to sync (N)" in the problem sheet and on the account card, for the active server, while N > 0. The sign-out, edit and delete confirmations use the same count. | `PendingChangesDao` |
| List | One row per change: kind, item name (never an id or address), and its state: Waiting, Needs sign-in, Not accepted, Not confirmed, Conflict. A like the server refused for good is Not accepted, with **Discard** and **Retry**. A share edit that differs on the server says so, and that Retry writes over it. A radio change says more: "Not supported by the server", "Not allowed for this account", "Couldn’t be saved", or "Server problem, will retry" while it waits on a server problem (`RadioPendingPresentations`, [S10](#s10-a-radio-change-and-an-unclear-server-answer)). **Retry** is offered only where it is safe ([§7.7](#77-fences-and-guarantees)). **Discard** reverts the projection. | `PendingChangeRules`, `PendingChangeActions` |
| App-wide messages | A refused rating, and a queue conflict with **Review**. Each is announced once per `serverId\|operationId\|revision`, one at a time, and only marked shown once on screen. | `AttentionPrompts`, `AttentionMessagePresenter` |
| Inline cards | Playlist page (also the [visibility question](#the-visibility-of-a-playlist)), Player → Queue, radio list and editor | Owning screens |

### 7.9 Writes outside the outboxes

| Kind | Operations |
| --- | --- |
| Direct request, never queued | "Now playing", share creation, library scan and server-side podcast download. They are direct by decision ([ADR-002](decisions/ADR-002-outgoing-changes.md), 002-8 and its "Not invariants"). Details below. |
| Refused on the phone | <ul><li>a change the server is known not to support (`NOT_SUPPORTED`: the API version predates the operation, or the server's documentation says so);</li><li>a radio change on another server's station;</li><li>a share edit while a revoke is queued;</li><li>a playlist edit while its deletion is queued;</li><li>an episode removal while its channel removal is queued;</li><li>Add to playlist when the online pre-read says the playlist is gone;</li><li>the track editor offline with no saved tracks.</li></ul> |
| Phone only | Pins, local radio stations, downloads, settings. |

The direct requests are also sent without a connection (G-09, G-01):

| Operation | Sending | What the user sees on failure |
| --- | --- | --- |
| `createShare` | Once. Not sent when `NOT_SUPPORTED`. | A message: offline, not supported, or "Couldn't create the share. The server didn't confirm it." If the answer is lost, the link can exist on the server. |
| `downloadPodcastEpisode` | Once. Not sent when `NOT_SUPPORTED`. | A message: offline, not supported, or failed. |
| `startScan`, then `getScanStatus` | The start once; the status again while the scan runs and Settings shows it. Not sent when `NOT_SUPPORTED`. | A message. Start: not an administrator, not supported, offline, or failed. Status: offline or failed. |
| "Now playing" (`scrobble`, `submission=false`) | Once, when scrobbling is on. | Nothing: it is dropped, as it only describes this moment. |

These requests use the normal HTTP client, which keeps OkHttp's default retry on a broken connection; only the outbox's write client switches it off (`OutboxWriteClient.kt`).

### 7.10 The saved play queue

The phone keeps one queue per server: an ordered sequence of entries, in which a song can be more than once. One entry is the song to come back to, with its position.

| Question | Rule |
| --- | --- |
| Writing an edit | Add, "play next", remove, move, shuffle, "Undo", a new queue and the remote control's edits write the rows and, where one is due, the `play-queue-snapshot` entry in one transaction under the server's epoch fence: both or neither. All writes of the saved queue run on one thread, in the order asked for. |
| Who saves a new queue | The screen or the remote control that starts it saves it once, with its start song and position. In Full and Play the session saves the queues of other controllers (car, voice) and, of the app's own starts, only that of a podcast episode. Libre has no such save by the session: there a podcast start keeps the old saved queue. In every variant, a file opened from outside the app does not become the saved queue and is not sent as part of a play queue; the saved queue is cleared. |
| Restoring into an empty player | When a screen or the service puts the saved queue back, nothing is written: the entries, the song to come back to, the outbox and the server stay as they are, with sync on or off. |
| When an entry is due | For an edit: play queue sync is on, the queue is not empty, and a queue has been exchanged with the server before or a change already waits. Otherwise an edit writes only the rows. Before the first exchange, the first save during playback (or "Save queue") writes the first entry. That save has no baseline, so it replaces the queue the server holds ([§7.7](#77-fences-and-guarantees)). With sync off, playback saves nothing for the server. |
| Sending | After an edit, when no other edit follows for 3 s (one timer, restarted by each edit, no polling). Any other trigger sends it earlier, and after the process ends the next start sends it. A save during playback reads the rows in the transaction that writes its entry and is sent at once, so it never replaces a newer edit. |
| Song and position | An edit keeps the entry to come back to and its position. When that entry is removed, the next one that stays starts from the beginning, else the one before it. A new queue starts at its chosen entry and position. After an edit, a player that plays or is about to saves its own position 2 s later. When the song on the screen is not in the saved queue, "Save queue" sends the saved queue's own song and position. |
| Never written | From "Undo" and from the LAN receiver's edits of the queue on the phone: items without the app's data (another sender's, or not verified for the account in use) and radio stations. A file opened from outside the app never goes into the saved queue: its id is not one of the account's songs. The remote control loads and edits no queue once the server entry it was started for has another address or user name; a password change does not stop it. An emptied queue writes no entry and the server keeps its queue; a waiting change stays, also through sign-out. Only the remote control's "clear" drops a waiting change, not one in conflict or being sent. |
| What the server can hold | The requests used name the current song by its id alone, so for a repeated song the server cannot tell which entry is current; the phone can. LMS does not give a saved queue back in its order, so a queue save there ends in the question of [§7.7](#77-fences-and-guarantees); this can also follow an edit made while paused. |

## 8. Playback and downloads

### 8.1 Playback

A song plays offline from:
- a completed download. A downloaded podcast episode counts, looked up by its stream id (`EpisodeStorage`); an episode queued before its download completed is re-addressed to the stored copy;
- a file in a chosen download folder, matched by artist, title and album (G-15);
- a stream cached whole. Offline, a whole cached copy at another quality also counts.

A partially cached stream does not count.

**Bounded wait.** A **wait** is open while the user wants sound and none is coming. It ends in sound, or in a failure when the server stays **silent** past its budget. Silent means no playback data transfer started or delivered bytes (`ServerAnswerMeter`, a Media3 `BandwidthMeter` wrapper). Every answer moves the deadline, so a slow stream that keeps delivering never fails.

```mermaid
stateDiagram-v2
    [*] --> Requested: play requested
    Requested --> Playing: song has a local copy
    Requested --> Failed: known offline, no copy
    Requested --> Connecting: otherwise
    Connecting --> Playing: server answers, ready
    Connecting --> Failed: silent for 8 s
    Playing --> Reconnecting: interruption
    Reconnecting --> Playing: recovered
    Reconnecting --> Playing: copy stored under another address
    Reconnecting --> Failed: silent for 12 s
    Failed --> Requested: Play or Retry
```

| Situation | Behaviour | Code |
| --- | --- | --- |
| Play requested (a tap on a song or list, Play, Retry, next, previous, the queue moving on) | A local copy plays. If the app is known offline (`OfflineMode`) and the song has no copy, it pauses at once and fails. The person's own Play and Retry check the server first when it is marked unreachable ([§5.4](#54-pings), `PlayRequest`); automatic play requests (the queue moving on, a car or headset) fail at once when the app is known offline. Otherwise the song is **Connecting**: the server may stay silent 8 s (`CONNECT_BUDGET_MS`). | `StoredCopyFallback.startOutcome`, `BaseMediaService.onWaitOpened` |
| Playing, then an interruption | **Reconnecting**: the server may stay silent 12 s (`RECONNECT_BUDGET_MS`). Recovered: it plays. A copy of the song stored on the phone under another address: that copy plays (tried once). Otherwise it fails. | `PlaybackRecoveryPolicy`, `BaseMediaService.onConnectivityGiveUp` |
| Retries inside a wait | After a recoverable error: waits of 0, 1, 2, 4 and 4 s, at most 5 per **episode**. A stream that played a few seconds and drops within 60 s (`HELD_MS`) keeps the count. A network change prepares a failed player at once, only while a wait is open. | `PlaybackRecovery` |
| Failure | `pause()` and `stop()`; queue and position are kept. Nothing is prepared again until the user's Play or Retry, even when the network returns. Songs are never skipped. | `BaseMediaService.onConnectivityGiveUp` |
| Where a failure is shown | The service publishes it (`PlaybackFailureNotices`); `MainActivity` shows the app's message bar for about 5 s, with Retry: "You're offline. Couldn't play this song." for a connectivity failure, else "Couldn't play this song." and the reason. The notification says "Playback stopped: this song isn't available offline." for a connectivity failure. Android Auto shows the bar's sentence, without Retry ([Android Auto messages](ANDROID_AUTO_MESSAGES.md)). The screens keep only the loading ring (`PlaybackStatusTracker`). | `PlaybackFailurePopup`, `PlaybackFailureText`, `CarErrorTextPlayer` |
| A download completes, the app goes offline, or the network is lost | Queued stream items of stored songs are re-addressed to the stored copy (500 ms debounce). | `QueueRemapPlan`, `BaseMediaService` |
| Cast, UPnP, LAN receiver | None of the above (G-14) | — |
| Hand-over to or from Cast or UPnP | Only the session's current player saves a resume point or completes an item (clears its resume point, counts a play, adds it to history). Nothing is saved past the start of an item that just finished, until it plays again. The player left behind is emptied when it can be (the phone player or a renderer). Switching between Cast and a renderer moves the current queue. **Known limit (simulation):** after an abrupt Cast loss in which the receiver reports position 0 for the same item, local playback continues at 0, and the stored resume point keeps the last Cast position only until the phone plays on. | `BaseMediaService.setPlayer` |
| A receiver's queue known in part | A Cast receiver does not describe its whole queue (after a restart of the app or of the playback service, or for another sender's queue), and an entry without its description has no address. A hand-over loads only the entries that can play. If the current song is one of them, it keeps its position and play state. If not, the player stands at the nearest one (the following one at the same distance), at 0 and paused, so no other song starts by itself. If none is left, the player stays empty. | `BaseMediaService.setPlayer` |
| Back to the saved queue | When entries were left out at a hand-over from Cast to the phone, the current song stayed and it is verified and in the saved queue, the saved queue is read in the background and its entries are placed before and after that song, which is not touched. A repeated song takes the place with the same neighbours as far as the receiver told them, else the first. The queues are not compared: it is the phone's own queue again, and it is only read. Nothing changes if, meanwhile, the service ended, the session's player, the hand-over, the server or account, or the player's entries changed, a change of the saved queue was asked for, or the song playing then is not verified or not saved. **Not covered:** Cast straight to a renderer. | `BaseMediaService.restoreSavedQueueAround`, `SavedQueueSource` |
| Queue screen and player differ | The screen shows the saved queue and edits by its row numbers; the player can hold a part of it or another list (above). Remove, move and the actions on the upcoming songs change the player only where it holds the shown song at every row they touch; otherwise only the saved queue changes. "Upcoming" starts after the current song, found by its id. Deletions by a player's index (continuous play, instant mix) delete saved rows only if the rows hold the same ids there. "Add to queue" adds at the end of both; "play next" after the current song's row; "Undo" of a removal puts the row back where it was and gives the song to the player only where it holds the shown songs around that place. | `MediaManager`, `QueueRepository.deleteRange`, `upcomingStart` |
| An item given back by a Cast receiver | The Cast player keeps the app's own item while it remembers it. Otherwise (a queue sent by an earlier run of the app, or one that repeats songs) the item is rebuilt from the receiver's answer. **One rule:** the hand-over name (below) says which queue an item belongs to; checked data says what the item is. `CastMediaItemConverter` adds one entry to the item's Cast custom data: type, duration and a check value (HMAC-SHA256, first 16 bytes) over the content id, type, duration, server address and user name, keyed with the id of the active server entry. The entry counts only on an item with a hand-over name whose check value matches, so only for the same server entry, address and user on this installation. Title, artist, album and cover are read from what the receiver repeats. **Without it nothing about the item is recorded or reported** (no resume point, completion, play, history, last-played time, "now playing" or automatic play-queue save): another sender's item, one sent by an earlier app version, another server, address or user, or changed data. It still plays and obeys the controls. A rebuilt item that passes the check holds the account in use (row "Cast and a change of account"). | `CastMediaItemConverter`, `BaseMediaService.isHeld` |
| Cast returns with an earlier queue | A Cast player without a session cannot be emptied. When the session comes back it empties itself first, and the receiver can still answer with the queue it had before. **Recognized by name:** each hand-over gives the items it loads a new random name. `CastMediaItemConverter` sends it before the song id in the item's Cast content id, which the receiver repeats; an item added while casting is sent with the current name. Nothing reported about an item of an **earlier** name is recorded or sent (no resume point, completion, play, history, last-played time, "now playing", continue-play fetch or automatic play-queue save), in whatever order the reports come. What the Cast player still shows by itself before the receiver's first answer is held back too, until one of those items is reported removed or the next hand-over. An empty queue handed over replaces nothing: the receiver's queue is then the real session, and its items are recorded under the rule above and the account rule below. | `BaseMediaService.isHeld`, `HandOverName`, `CastMediaItemConverter` |
| Cast and a change of account | **Account:** server entry id, address and user name (`SignedInAccount`); the password is not part of it. Every item the service or the session gives a player has a name, and the name holds the account in use at that moment, in memory only. The name is also renewed when an item is named for a server entry other than the one it was made for, so two entries never send the same song under one content id. An item is **for another account** when, under the current name, the server entry differs (an edit of the entry alone does not count: a confirmed **Same library** keeps the queue that is playing, and another account or library ends the session, [§4.2](#42-server-ownership)); under any other name, when any of the three differs. Nothing about it is recorded or sent. It loses its data when the service gives it to a player again (hand-over, replacement), and controllers of the Cast player see it without that data, so a screen that gives it back ("Undo") records nothing. The queue re-maps leave items that are not recorded as they are. | `SignedInAccount`, `HandOverName`, `BaseMediaService`, `CarErrorTextPlayer` |
| "Undo" and late songs after a change of account | A removal undone under another account does nothing. A replaced queue undone under another account only plays the songs, without the app's data: no saved row, outbox entry, play or position. This also holds for a queue that a Cast receiver still showed from before the change. Late work follows one rule: what was asked for or read for one account does not change the queue of another. This covers the songs of a mix or of continuous play, a saved queue being loaded, offered or restored (also at the start, and for a headset or car play command), a queue or a shuffle being prepared, a radio station being started, and new addresses for queued songs. The account that asked is compared with the one in use where the queue is changed, and a late result is dropped. | `SignedInAccount.isInUse` (`library/server/ActiveServer.kt`), called where the queue is changed; `QueueSnapshot`, `QueueRemoval`, `BaseMediaService.isOfAnotherAccount` |
| Limits of the above (simulation; real Cast hardware is not yet verified) | A receiver that gives a held song the same queue id again is not recorded for it until a reported removal or the next hand-over. A queue that another phone running Cithara sends to the same receiver is not recorded: its check value does not match here. If the session is lost again before the receiver answers, the phone receives an empty queue; if nothing is played before Cast returns, the earlier queue can be recorded again. A receiver that drops the custom data gives back items about which nothing is recorded; one that refuses a new queue keeps the earlier one, which is held as above. The Cast library repeats no artist or album for the app's items: a history entry first written from a rebuilt item has the title and cover, but no artist, album or link to the album (an entry or resume point that already has them keeps them). A rebuilt radio station shows the title it was sent with as the station name. Controllers see a queue without its data only from the Cast player's next report after the account changes. Ids an earlier version saved for another account stay until the queue is replaced. An item given while nobody is signed in counts as another account's. If the account changes while Cast stays connected, the receiver keeps the queue and the other account adds a song, a queue handed over before is not recorded again when its own account returns. | — |

These rules apply to the phone's own player only. "Now playing" is not queued ([§7.9](#79-writes-outside-the-outboxes)). Completed plays of songs go to the play outbox when scrobbling is on, and to local history always; an item with no type records neither.

### 8.2 Downloads

Media3 and WorkManager network requirements need a validated network, which a LAN-only Wi-Fi never has. So downloads that may run carry no requirement, and `DownloadGate` decides from the connection status (`DownloadRequirements.holdFor`):

| Condition | Media3 manager | Folder works |
| --- | --- | --- |
| Allowed | Resumed, no requirement | No constraint |
| No usable network | Requirement `NETWORK`, resumed, so Media3 can restart the service later | `CONNECTED` |
| "Download only on Wi-Fi" on a metered network | Requirement `NETWORK_UNMETERED` | `UNMETERED` |
| Network up, but server unreachable or sign-in needed | Paused | Retry at the next check |

| Event | Behaviour |
| --- | --- |
| Transport failure, or error 0 with any wording | The row stays as "Couldn't download · will retry". `download-retry` is scheduled: `KEEP`, first run after 45 s, backoff from 30 s, at most 6 runs per server per outage. Each run probes the server first and re-sends only if it answers. |
| Final error body (for example a missing song, error 50 or 43) | The row is deleted. |
| HTTP 403 without a specific code | The row stays as failed: no sign-in and no retry timer of its own. A reconnect or "Retry failed downloads" sends it. |
| Credentials refused (401; 40, 41, 42, 44) | The row stays. If the request is for the saved server's current address and user, the sign-in flag is set; after sign-in, queued and failed downloads are rebuilt with the new credentials, keeping their cache key. |
| Counted reconnect, "Retry failed downloads" | Waiting downloads may run, and failed ones are re-sent. The run count is reset. |
| Download completes | The player-size song and album covers are kept in Glide (not with Data saver). |

A podcast episode is downloaded like a song, by its stream id with `type` = `podcast`, in both storages. Limits: LMS refuses `download` for an episode, so it cannot be saved; Nextcloud Music redirects to the podcast's own site, which the phone must reach ([API client §16](API_CLIENT_ARCHITECTURE.md#16-limits-to-know)). Downloads are listed by the Downloads screen from Room, episodes included, with a "Waiting" group for queued rows. Folder downloads behave differently (G-15).

**Implementation rules**

- **Requirement or pause.** Design intent: Media3 schedules the job that restarts the download service after a process death only while the manager waits for a requirement and is not paused.
  - So a wait that a requirement expresses (no usable network; "Download only on Wi-Fi" on a metered network) uses that requirement, with the manager resumed.
  - Only a wait it cannot express (the server unreachable, sign-in needed) pauses.
  - On the test AVD the restart came from the system restarting the download service; no `PlatformScheduler` job was seen ([§10.7](#107-not-verified)). A job's network constraint would need a validated network anyway.
- **Order.** `DownloadGate.applyHold` pauses before it relaxes the requirement, and sets a requirement before it resumes.
- **Re-evaluation.** `onServiceCreated` re-evaluates; `FolderDownloadWorker` checks the same and asks for a retry; the counted reconnect (`DownloadUtil.onReconnect`, from `LibraryRuntime`) lets them go. The folder works' constraints follow every change (`FolderDownloads.updateConstraints`), and a waiting wake posts no notification.
- **Credentials.**
  - A download request gets a server's credentials only if its address and user are that server's ([ADR-004](decisions/ADR-004-server-and-account-isolation.md), 004-5). Otherwise it stays unchanged: a failed one is not re-sent, and its refusal is not reported.
  - The same holds when the saved server is missing or unreadable. A folder download then waits and retries, within its attempt limit.
  - `DownloaderManager` reports the other refusals (`SignInSignals.onWriteNeedsAuthentication`), so "Sign in needed" shows and the gate holds the downloads.
  - On `signInCleared` (an accepted sign-in), `DownloadUtil.refreshDownloadCredentials` rebuilds the queued downloads the gate held and re-sends the failed ones. The rebuild is `DownloaderManager.refreshQueuedCredentials`: same id, original `customCacheKey`, only addresses with stale credentials, idempotent.
  - A saved server form that keeps the library ([ADR-004](decisions/ADR-004-server-and-account-isolation.md)) calls `DownloadUtil.followServerEdit`: queued and failed downloads are rebuilt from the saved server, signed in or not, when that entry has a password. An `https` request is rebuilt as `http` only after the person agreed to turn off encryption ([§4.2](#42-server-ownership)); otherwise it stays unchanged.
  - "Download" on a waiting or failed song keeps the row's address as the cache key if it is for the active server and user, and sends current credentials. Otherwise it builds a new address and removes the part stored under the old key, unless another download uses it. A completed download keeps its address.
  - `retryFailed` rebuilds each request with `MediaUrlFactory.withCredentials` and keeps the first address as `customCacheKey`, because the player finds a downloaded song by that key (Media3 1.11.1 takes the new URI when an id is added again).
  - It sends only failed entries that have a state-0 row of the server, and drops the others from Media3's index.
- **Recording.** `DownloaderManager` attaches its own recording listener (completion, failure, restart, removal). So a manager built in a process where the service never ran, such as the retry work's, records its downloads too. The service's listener only posts notifications.
- **Retry budget.**
  - `download-retry` (`DownloadRetryWorker`) retries while `runAttemptCount` is below 5, about 16 minutes per chain. It is cancelled when the failed rows are re-sent or the server's downloads are deleted. A run with no failed rows succeeds.
  - The runs are counted per server across chains (`Preferences.downloadRetryRuns`, not backed up, `DownloadRetryWork.MAX_RUNS` = 6). Once they are spent, no chain is scheduled until one of: the server's next successful download, a counted reconnect, or "Retry failed downloads" (`DownloadUtil.retryFailedDownloadsByUser`, off the main thread).

## 9. Design patterns

| Pattern | Category | Problem solved | Application and participants | Why | Code |
| --- | --- | --- | --- | --- | --- |
| Offline-first, Room as single source of truth (SSOT) | Architectural | Screens must work without the server | Repositories expose Room flows. Synchronizers alone write server answers into them. | Saved content shows at once ([ADR-001](decisions/ADR-001-offline-first.md), 001-1) | `M/library/album/AlbumLibraryRepository.kt` |
| Layered architecture with Repository | Architectural | Keep the UI unaware of data sources | Screen → ViewModel → repository → Room, synchronizer or remote client | Testable layers; Java and Kotlin callers share one data API | `M/library/`, `M/repository/` |
| Composition root (manual dependency injection) | Architectural | Wire long-lived components without a framework | `LibraryGraph`, `NetworkGraph`: lazy objects; constructors take dependencies | No framework: few objects, no generated code | `M/library/LibraryGraph.kt` |
| Stale-while-revalidate (SWR) | Data management | Instant content plus eventual freshness | Saved rows first, then a pass if one is due ([§6.2](#62-a-revalidation-pass)) | Show data at once, ask the server only when useful | `SyncPolicy`, repositories |
| Outbox (durable intent) | Data management | Changes must survive restarts, offline periods and server outages | Rows in `outbox_entry` and `favorite`, delivered only by processors | Changes made offline are never lost or refused for being offline | `M/library/outbox/` |
| Optimistic local projection | Data management | Show a change before the server confirms it | `effective_rating`, hearts, playlist summary projection, share and station drafts; reverted on refusal or Discard | The phone's state is visible offline | `M/database/userstate/`, `PlaylistSummaryProjection` |
| Data partitioning by server | Data management | Several servers on one phone | `server_id` prefix on every key; server-scoped purge | A server switch selects a partition, no re-download | [ADR-004](decisions/ADR-004-server-and-account-isolation.md) (004-3) |
| Coalescing (latest intent wins) | Data management | Avoid sending stale intermediate states | Likes per item, latest queue snapshot, share edits per share, deletion supersedes edits | Fewer writes; the server ends in the user's final state | `FavoriteOutboxProcessor`, `QueueSnapshotOutbox` |
| Reconciliation by authoritative read | Data management | A lost reply leaves the outcome unknown | `OutboxHandler.reconcile` checks a fresh server read before resending | Avoid duplicates for operations that are not safe to repeat | handlers per feature |
| Evidence-based failure detection | Resilience | One slow endpoint must not turn the app offline | Connect-phase failure = evidence; mid-exchange failure → one confirming probe | Stability on slow links | `FailureCause`, `ServerReachabilityInterceptor` |
| Reachability check (not a circuit breaker) | Resilience | Do not wait for a server that did not answer | While the server is `UNREACHABLE`, automatic passes and outboxes wait, and network-only reads come from the HTTP cache. Any answer ends that state. It is in memory only, changes on evidence from real requests, counts no failures and never asks on a timer. Limits: [ADR-006](decisions/ADR-006-no-circuit-breaker.md) (006-2). Some requests ignore it (G-01). | No polling (P4); battery | `OfflineMode`, `ServerReachability` |
| Single-flight | Resilience | Duplicate concurrent requests | `SyncCoordinator` per sync key; `probeNow` per profile; the running pull and its reads; `KEEP` work | One request serves all waiting callers | `M/library/sync/SyncCoordinator.kt` |
| Exponential backoff with attempt cap | Resilience | Retry transient failures without endless traffic | Outbox 30 s → 15 min with 8 wake-up attempts; likes 8 or 3; `download-retry` 6 runs; playback recovery 5 retries (0, 1, 2, 4, 4 s) inside an 8 s or 12 s silence budget | Bounded retries instead of polling | `OutboxProcessor.backoffMillis` |
| Fencing token | Resilience | Late answers overwriting newer state | Server epoch for purges ([not every pass](#62-a-revalidation-pass)); revision per change | Correctness across purges and re-edits | `ServerChangeCounter`, `OutboxStore` |
| Idempotency-aware retry | Resilience | Repeating a write may duplicate it | Retry only for operations safe to repeat; a `ping` before a play report | Prefer an unresolved row to a silent duplicate | `PendingChangeRules`, `PlayReportOutbox` |
| Observer with a monotonic counter | Design | A boolean "online" loses short offline periods | Screens watch the reconnect count, not the offline flag | Every reconnect is seen exactly once | `ReconnectCounter`, `ReconnectGate` |
| State machine | Design | Consistent states and transitions | Screen states ([§6.4](#64-screen-states)), outbox rows ([§7.2](#72-row-lifecycle-generic-and-playlist-outboxes)), reachability ([§5.2](#52-reachability-and-evidence)) | One rule per concern; no hand-rolled states | `SectionAvailability`, `OutboxProcessor` |
| Strategy | Design | Per-feature delivery rules in one processor | One `OutboxHandler` per kind: `send`, `reconcile`, `confirmed`, `refusalState`, `isReady` | One processor for many change kinds | `OutboxProcessor.kt` |
| Interceptor chain (Chain of Responsibility) | Design | Cross-cutting request handling | OkHttp interceptors: reachability evidence, offline cache, probe timeout | Every request feeds evidence without changes at the callers | [API client §4](API_CLIENT_ARCHITECTURE.md#4-one-api-call-end-to-end) |
| Adapter | Design | Java screens cannot call suspend APIs | `*Bridge` classes and `LiveData` wrappers | Java screens stay in Java | `PlaylistMetadataBridge`, `RadioOutboxBridge` |

## 10. Applicability, boundaries and gaps

| Status | Meaning |
| --- | --- |
| **Full** | Saved data shown offline and changes queued, within the stated scope |
| **Partial (by design)** | Applies under conditions, or to part of the feature. The limit is deliberate: a decision or a reason is recorded in an ADR or in the code. |
| **Partial (gap)** | Partial only because of a gap ([§10.5](#105-implementation-gaps)) |
| **Excluded** | Deliberately not applied, for a reason stated in an ADR or in the code |
| **N/A** | Phone-only, or no server involved |
| **Gap** | Should follow the architecture but does not ([§10.5](#105-implementation-gaps)) |

A gap id in the note of a **Full** or **Partial (by design)** row is a separate defect. It does not cause the status.

### 10.1 Library and browsing

| Feature | Status | Offline behaviour for the user | Rationale or note |
| --- | --- | --- | --- |
| Home album lists (Most played, Recently played, Recently added, New releases) | Full | Saved lists of 20; "No content" when known empty | — |
| Starred: Home rows and full lists | Full | Saved favourites with pending likes applied | The pass is not offline-gated (G-01) |
| Home playlists row | Full | First 20 saved playlists, in the Home sort order | — |
| Library samples, catalogues, genre filter | Full | Saved lists for the selected music folder | — |
| Album and artist pages, artist info, top songs, album notes | Full | Saved. A never-fetched album shows its downloaded tracks; a never-fetched artist shows its saved albums. | A partial track list is never shown as the album (`AlbumDetail` D-3). Detail passes are not offline-gated (G-01). |
| Playlist page | Full | Saved snapshot | The request is not offline-gated (G-01) |
| Radio, server stations | Full | Saved list with pending changes overlaid; shown calmly as saved-only when the server's list cannot be loaded | — |
| Discovery | Partial (by design) | Saved pick. A tap on a song (its instant mix) and "Shuffle all" are refused. | 1 h reuse: `DiscoverySection`. Refusals: "no saved copy to fall back on" (`ServerActions`, `HomeMixes`) |
| Flashback | Partial (by design) | Decades from the saved catalogue; a decade's list falls back to downloads | Decades: the saved catalogue "works offline" (`AlbumRepository.getDecades`). List: downloads stand in by decision OUX-2.04 (`SavedSongsSource`). Why the list is not saved: not recorded. |
| Made for you, Best of | Partial (by design) | Rows from saved favourites. Made for you needs the server to play; Best of plays saved top songs. | "No saved copy to fall back on" (`ServerActions`) |
| Play, shuffle, queue from an album, artist or playlist | Full | Server unreachable: the saved songs at once, with no request. No network: the request falls back to the saved songs. Instant mix is refused. | `ServerActions` |
| Continue listening | Full | Local resume points shown. The bookmark read follows the offline rule and the 5-minute window; offline nothing is sent. | `BookmarkSynchronizer` |
| Home "Show all" album lists | Partial (by design) | The saved preview of 20, with no total | The preview stands in by decision OUX-2.04 (`AlbumListPageViewModel`). Why the longer list is not saved: not recorded. |
| Song lists by genre, filter, decade; artist "Show all songs" | Partial (by design) | Downloaded matches, or saved top songs | Stand-ins by decision OUX-2.04 (`SavedSongsSource`). Why these lists are not saved: not recorded. |
| Music folders, folder index, directories | Partial (by design) | HTTP cache answer, at most 30 days old; nothing where the server forbids storing | SCR-17 (`CacheUtil`). A pull asks the server for the folder list, index or directory. Gaps: folder Play and Download are refused offline (G-09). |
| Home Shares | Partial (by design) | HTTP cache answer (the last one read, by a pull too; a failed pull or Retry does not replace it, a failed plain read can) plus pending edits and revokes; nothing where the server forbids storing | SCR-17 (`CacheUtil`). Limits: [§10.6](#106-limitations-by-design) |
| Podcast catalogue and channel page | Partial (by design) | HTTP cache answer (the last one read, by a refresh too; a failed refresh does not replace it, a failed plain read can); nothing where the server forbids storing. A cached empty answer shows the offline text. | SCR-17 (`CacheUtil`). Limits: [§10.6](#106-limitations-by-design) |
| Podcast episodes | Partial (by design) | Downloaded episodes play and are listed in Downloads. Episodes not on the phone are dimmed, with Play disabled. | Audio must be on the phone, as for Phone playback (`OfflinePlayability`) |
| Search | Partial (by design) | Offline: saved albums, artists, playlists and downloaded songs from Room, no request; the last query re-runs on reconnect | Offline answer by decision OUX-3.01 (`SavedSearch`). Why songs are limited to downloads: not recorded. Gap: own state handling (G-10). |
| Lyrics | Partial (by design) | Shown only if saved, by "auto download lyrics" or by the user | Saved on demand; offline, nothing is sent (OUX-2.07, `PlayerLyricsRequests`) |
| Item links (`cithara://`, the player's album and artist line) | Full | Songs, albums, artists and playlists open from saved data when the server cannot answer; nothing is sent offline. "Gone" on the server wins over a saved copy. Genre and year links open list pages with their own offline rule. | `SavedLinkLookup`, `ArtistLinkLookup` |
| Your top songs, Downloads, local radio stations | N/A | Phone only, always the same | — |
| Radio directory (radio-browser.info) | N/A | External service; offline text from device connectivity | Not the music server |

### 10.2 Writes

| Operation | Status | Behaviour | Rationale or note |
| --- | --- | --- | --- |
| Likes, ratings, bookmarks, plays, queue snapshots, share edits and revokes, podcast add and remove, radio changes, every playlist change | Full | Saved, shown and delivered later ([§7](#7-writing-data)) | — |
| Load queue from the server | Excluded | "Can't be loaded offline" | "A stale saved queue must not answer in place of the offline text" (`BookmarksService`) |
| Instant mix (notification), continuous play | Excluded | Refused offline | "A mix needs the server" (`BaseSessionCallback`); "no server to ask" (`ContinuousPlayRun`) |
| Instant mix (player chip) | Partial (by design) | Sent anyway; offline or failure text | "An answer also brings the app back online" (`PlayerInstantMix`) |
| Share link creation, library scan, server-side podcast download | Excluded | Sent, then the offline or failure text; nothing queued | [ADR-002](decisions/ADR-002-outgoing-changes.md): they work only as an immediate request to the server; each deals with its own failure. Gap: G-09. |
| "Now playing" | Excluded | Sent on every song change, even offline; lost on failure | [ADR-002](decisions/ADR-002-outgoing-changes.md): it only describes this moment, so a late report would be wrong. Gap: G-01. |

### 10.3 Playback, media and devices

| Feature | Status | Offline behaviour | Rationale or note |
| --- | --- | --- | --- |
| Phone playback | Partial (by design) | Stored and fully cached songs play. A song with no copy fails at once; a silent server fails it after 8 or 12 s, with a Retry message ([§8.1](#81-playback)) | Audio must be on the phone (`OfflinePlayability`) |
| Downloads (app storage) | Full | Gated, bounded retry, credential refresh ([§8.2](#82-downloads)) | [ADR-011](decisions/ADR-011-downloads.md) |
| Downloads to a chosen folder | Partial (gap) | Files play | G-15 |
| Streaming cache, queue pre-cache | Partial (gap) | Whole cached songs play. The pre-cache ignores offline mode. | G-05 |
| Artwork | Partial (by design) | Cached covers; another cached size; the album cover in the player; a placeholder | Covers are cached as shown; a downloaded song keeps its covers (SCR-18, `DownloadArtwork`) |
| Android Auto | Partial (by design) | From Room: albums, artists, playlists, starred lists, the Home album lists, genres and radio stations (the phone's own included), and their contents; a genre lists its downloaded songs, Podcast the downloaded episodes, newest first. The same saved lists stand in when a request fails. Folders: the HTTP cache answer, at most 30 days old; a level not held shows the message row; folder songs carry the download mark. Search and voice match downloaded songs. Random songs show the message row. A mix sends no request and is refused with "No connection" or the server's status title ([Android Auto messages](ANDROID_AUTO_MESSAGES.md)); what was playing goes on. | Saved library and search by decision OUX-3.05; search returns downloaded songs, "all of which play from the phone" (`AutomotiveRepository.searchSaved`). A genre's songs: the phone's stand-in, OUX-2.04 (`CarBrowseFallback`). Podcast: the car cannot dim rows, so episodes not on the phone are left out (`AutomotiveRepository.getNewestPodcastEpisodes`). Folders: SCR-17 (`CacheUtil`). Random songs and mixes: nothing saved can stand in for them (`CarBrowseFallback`; "A mix needs the server", `BaseSessionCallback`). Separate defects: G-01, G-05. Libre has no Android Auto. |
| Chromecast | Partial (gap) | The receiver fetches server URLs; no offline skip or recovery | G-14; Full and Play flavours only |
| UPnP/DLNA | Partial (gap) | The renderer fetches the server stream URL; no offline rules | G-14 |
| LAN remote control | Partial (gap) | The device link needs no music server. The receiver loads each song from its own server; any failure aborts the load. | G-14 |
| Widget, equalizer, sleep timer, speed | N/A | Mirror or control the local player | — |

### 10.4 App, account and background

| Feature | Status | Behaviour | Rationale or note |
| --- | --- | --- | --- |
| Sign-in and server list | Partial (by design) | "Open offline" with a stored password and a saved library; checks wait for a network | Any other failure concerns the credentials or the address, "which an offline entry would hide" (`OfflineEntryRule`) |
| Sign out, server edit and delete | N/A | Local, with confirmations ([§4.2](#42-server-ownership)) | — |
| Music folder setting | Partial (by design) | HTTP cache answer, where the server allows storing; reloads on reconnect if never loaded | SCR-17 (`CacheUtil`) |
| Server capability profile | Full | The stored profile is kept; the server is asked again when it is back | — |
| Backup and restore, crash reporter, diagnostics, account card | N/A | Phone only | — |
| Play trial and purchase (Play flavour) | N/A | Access works offline; buying needs Google Play | "So a paying user is not locked while offline" (`PlayUnlock`) |
| Background library sync | Partial (gap) | Not on a LAN-only Wi-Fi; the starred step is not offline-gated | G-06, G-01 |
| Outbox jobs | Full | In-process delivery covers a LAN-only Wi-Fi | [ADR-001](decisions/ADR-001-offline-first.md) (001-3), [ADR-002](decisions/ADR-002-outgoing-changes.md) |
| Download works | Full | No network constraint while a network exists | [ADR-011](decisions/ADR-011-downloads.md) (011-1) |

### 10.5 Implementation gaps

These are observed in code. None is backed by a recorded decision.

| ID | Gap | Consequence for the user | Evidence |
| --- | --- | --- | --- |
| G-01 | Some requests ignore offline mode:<ul><li>the starred, album-detail and artist-detail passes;</li><li>the playlist page, song lists and album notes;</li><li>the player's `getSong`;</li><li>"Now playing", the LAN receiver, and the requests that extend an Android Auto mix already playing.</li></ul> | <ul><li>Wasted requests and waits.</li><li>After the 1 h window, empty starred sections show the offline text instead of "No content", because the failed pass sets `lastError`.</li></ul> | `StarredRepository.kt` (`cachedItems`), `AlbumLibraryRepository.refreshAlbum`, `ArtistLibraryRepository.refreshArtist`, `BaseMediaService.kt`, `F/service/TracksChangedExtension.kt` |
| G-04 | `ServerChangeCounter.changed()` has no production caller, so every `ServerChangeGate.changed()` returns false. `ReconnectRevalidator.onServerChanged` has no caller either. | The "server changed" reloads of Home, the pages, Radio and the catalogues never run. The impact depends on whether a switch recreates the ViewModels (not verified). | `M/library/sync/ServerChangeCounter.kt`, `M/ui/section/ServerChangeGate.kt` |
| G-05 | Connectivity checks outside the shared snapshot:<ul><li>`QueuePreloader` (`activeNetwork != null`);</li><li>`isActiveNetworkMetered` in the Home starred-download row and the download notification;</li><li>`MusicUtil.getActiveTransport`;</li><li>`CarBrowseFallback`, which composes its own offline state.</li></ul> | <ul><li>Two definitions of "metered".</li><li>The pre-cache tries while the server is away.</li></ul> | `QueuePreloader.kt`, `HomeTabMusicFragment.java`, `DownloadProgressState.java`, `MusicUtil.java`, `CarBrowseFallback.kt` |
| G-06 | `library-sync`, `library-sync-now`, `favorite-outbox` and `outbox-held-retry` require `CONNECTED`, a validated network. | On a LAN-only Wi-Fi, no background refresh, and no delivery while the app is not running. | `M/library/sync/SyncScheduler.kt` |
| G-07 | The playlist outbox has its own loop with a copied backoff. Its own pass works out no wake-up: a generic pass or a like flush does, and then counts its rows under 8 attempts. An unanswered wake-up does not postpone them, and they are not capped at 8 attempts. | Playlist retries depend on other passes and triggers. | `M/library/playlist/PlaylistMetadataOutbox.kt`, `OutboxProcessor.postponeUnanswered` |
| G-09 | Direct actions are sent before checking offline mode, although `ActionFeedback.blockedOffline` exists. Folder Play and Download are refused offline although the folder is shown from the cache. | A wait, then the offline text; or a refusal that is not needed. | `LegacyActionMessages.kt`, `DirectoryFragment.java` |
| G-10 | Search builds its own loading, offline and failed views. | Different look and rules from other screens; against the shared screen states ([§6.4](#64-screen-states)). | `SearchFragment.java` |
| G-12 | Shares, podcasts and radio always show the pending text, even online. | "Waiting to sync" when the change is about to be sent. | `OfflineNotice.queuedMessage` callers |
| G-14 | Cast, UPnP and the LAN receiver get none of the offline playback rules. The LAN receiver has no saved fallback. | Playback on these devices stops on the first failure. | `BaseMediaService.kt`, `M/lan/LanReceiverService.kt` |
| G-15 | Folder downloads:<ul><li>no "Waiting" row;</li><li>a 4xx is final;</li><li>no "Sign in needed";</li><li>not retried by `download-retry` or a reconnect;</li><li>files are matched across servers by artist, title and album.</li></ul> | Less recovery than app-storage downloads. A file can play for another server's matching song. | `M/util/FolderDownloadWorker.kt`, `M/util/MappingUtil.java` |
| G-17 | `ServerProblem.NotSubsonic` is defined and has a text, but is never set. | None today. | `M/core/network/ConnectionStatus.kt` |
| G-18 | A share-edit conflict is kept as a `refused` row with a reason, not in the `conflict` state, and there is no "keep the server's" button beside Discard. | The list names the conflict; **Retry** writes the phone's value over the server's, after a read. | `M/library/shares/ShareMetadataOutbox.kt` |
| G-19 | Likes have no "sending" guard. | A like can be discarded while it is being sent. | `FavoriteIntentWriter.kt` |
| G-20 | Dead code:<ul><li>direct `setRating` methods;</li><li>`SharingRepository.updateShare`/`deleteShare`;</li><li>podcast create and delete in `PodcastRepository`;</li><li>`FavoriteOutboxWorker`, never enqueued;</li><li>`WriteOperation.START_SCAN` and `DOWNLOAD_PODCAST_EPISODE`;</li><li>`PlaylistMetadataOutbox.withTrackLock`, which would hold the playlist's lock across a request and has no production caller;</li><li>the `review` and `blocked` states, never written.</li></ul> | None. It risks misleading readers. | `M/repository/`, `M/library/` |
| G-21 | Lists kept only in the HTTP cache (podcasts, shares, music folders, folders, similar songs): the cache keeps answers in the order they arrive, not the order they were asked for. A late older answer, or a failed plain read, can replace a newer stored copy. | Offline, an older list than the one seen, or none, until the next good read. | `RetrofitClient` (the shared `Cache`), [§10.6](#106-limitations-by-design) |
| G-22 | The album catalogue, album list, artist index, starred, album page and artist page passes write without the epoch fence (the artist index uses it only for an inferred emptiness); a purge cancels and joins those running before it deletes. One that starts between the two can write. | Nothing of the removed library was seen to stay. After a server edit, the new library can be recorded as read while albums or artists are missing, until a pull or a later full pass (up to 7 days). No user action is known to start a pass then. | `LibraryCacheCleaner.purge` |

### 10.6 Limitations by design

- **No exactly-once delivery.** An uncertain write is resolved only where a fresh read can establish it. A play report with an unknown outcome is not repeated, so that play can be missing on the server.
- **Head-of-line blocking.** A refused, `auth`, uncertain or conflict row blocks later rows with the same ordering key until the user resolves it. For example, one channel's episode removals wait together.
- **Bounded automatic retry.** After the wake-up window, rows wait for a trigger. A long gateway outage ends only on a request that gets an answer.
- **Stale reachability.** A network change while the server is marked reachable sends no probe (`ServerReachability.recheckAfterNetworkChange`). The app learns that the server is out of reach from its next request, which can take the 10 s connect timeout (S9).
- **Memory-only state.** Reachability, the likes' budgets, the gateway-delivery floor and the playlist Undo window are kept in memory. A new process starts `UNKNOWN`, so its first read goes to the network.
- **Playlist Undo.** The window is 6 s, or the bar's duration plus 1 s. A bar that is not a Material snackbar does not extend it. Undo does not restore unsent edits that the deletion replaced.
- **Favourites from another client.** The album-list, album-catalogue and artist-index passes keep the favourite value already stored for a row, so a like or unlike made on this phone cannot flip back. A favourite changed on another client shows with the next favourites pass or the next album or artist page refresh, not with a Home list or catalogue pass. New rows take the server's value, or a queued like.
- **A lacking operation is asked again.** Support is never learnt from an answer. A removal the server cannot confirm is read and sent once per trigger and shows as "Not confirmed", with Retry and Discard.
- **A channel sent without its episode list** cannot prove that an episode is gone, so its removal stays unconfirmed.
- **A failed answer can replace a network-only list** when it answers a plain read (an opening or a reconnect). A refresh that fails is not stored, also behind a redirect ([API client §6](API_CLIENT_ARCHITECTURE.md#6-the-http-cache)). A pull of the music folders whose `ok` answer has no container keeps the copy and the folders on screen, and says "Couldn't update".
- **HTTP cache size.** 10 MiB, least recently used: cached network-only lists can be evicted.
- **A change delivered with no screen open** reads no list again. After a confirmed episode removal, the stored podcast list still shows the episode offline until the next refresh. A revoked share stays in the stored list too, but its saved marker corrects what Home shows.
- **HTTP cache entries follow the address and user name,** not the saved server: editing or deleting a server removes none. While one answer for an address is still being read, another for it is not stored, so the stored list can be the older. For both, and for a cache folder emptied while the app runs, see [API client §16](API_CLIENT_ARCHITECTURE.md#16-limits-to-know).
- **Later pages of a genre** are plain reads, so a server or proxy that declares a copy fresh can answer them from the cache, also after a pull.

### 10.7 Not verified

These were checked by reading source code only; nothing was run.
- **Not reached by the source reading:**
  - whether a failed direct request starts the confirming probe;
  - Cast with local addresses after an offline re-map;
  - whether Cast and UPnP routes are offered offline;
  - offline playback of radio streams. Downloaded podcast episodes were checked on an emulator: in the app's storage by `E2E016Test#aDownloadedEpisodePlaysOffline`, in a chosen download folder by hand;
  - the LAN sender side;
  - whether library clients answer from the HTTP cache when the phone has no network.
- **Device behaviour:** the Media3 service restart after a process death is the stated design intent ([§8.2](#82-downloads)). The device check saw the system restart the service rather than a scheduler job.

## 11. End-to-end scenarios

### S1. Browse the library online

**Goal:** open Albums.

**Patterns:**
- stale-while-revalidate;
- single-flight;
- fencing token;
- Repository.

```mermaid
sequenceDiagram
    actor User
    participant VM as AlbumCatalogueViewModel
    participant Repo as AlbumLibraryRepository
    participant DB as Room
    participant Sync as AlbumCatalogueSynchronizer
    participant Srv as Server
    User->>VM: open Albums
    VM->>Repo: observe the catalogue for the folder
    Repo->>DB: observe library_album
    DB-->>VM: saved albums, state DATA
    Repo->>Sync: ordinary pass, single-flight per key
    alt fresh, under 12 h
        Sync-->>Repo: skipped
    else due
        Sync->>Srv: getAlbumList2 pages, or the scan token is unchanged
        Srv-->>Sync: albums
        Sync->>DB: write page by page, then sweep in one transaction
        DB-->>VM: updated albums
    end
```

**Outcome:** saved albums at once, then any new ones appear.

**Failure:** the error code is saved and the albums stay, with "Couldn't update". The next ordinary pass waits for the 30 s cooldown.

### S2. Open the app with no connection

**Goal:** use the library in airplane mode.

**Patterns:**
- one offline definition;
- Room as the source of truth;
- HTTP cache answers;
- the screen-state machine.

```mermaid
sequenceDiagram
    actor User
    participant UI as Home and Library
    participant OM as OfflineMode
    participant Repo as Repositories
    participant DB as Room
    participant HC as Subsonic client and HTTP cache
    User->>UI: open the app
    UI->>OM: status
    OM-->>UI: NoNetwork, chip shows offline
    UI->>Repo: observe sections
    Repo->>DB: saved rows
    DB-->>UI: items, known empty, or nothing
    Note over Repo: gated synchronizers skip, no request
    UI->>HC: music folders
    HC-->>UI: cached answer up to 30 days old, or no answer
```

**What the user sees:**
- **saved items:** shown, with no extra notice;
- **known-empty lists:** "No content";
- **lists never loaded:** "You're offline, and nothing is saved on your device yet";
- **an album never opened:** its downloaded songs, as saved-only;
- **Search:** answers from Room and downloads.

### S3. Change data online

**Goal:** rate a song.

**Patterns:**
- outbox;
- optimistic projection;
- Strategy (`OutboxHandler`);
- revision fence.

```mermaid
sequenceDiagram
    actor User
    participant RS as RatingSubmitter
    participant RO as RatingOutbox
    participant DB as Room
    participant OP as OutboxProcessor
    participant Srv as Server
    User->>RS: four stars
    RS->>RO: enqueue
    RO->>DB: pending_rating and outbox row in one transaction
    DB-->>User: effective_rating shows four stars
    RO->>OP: requestOutboxWork, in process, also favorite-outbox
    OP->>DB: claim: online, row to sending
    OP->>Srv: setRating, single shot, no lock held
    Srv-->>OP: ok
    OP->>DB: commit: this revision confirmed, row deleted, rating confirmed
```

**Outcome:** the stars are the confirmation; no message is shown. The save returns at once, even while another change's request is slow.

**Failure:** a refusal hides the pending value and announces it once. An uncertain answer is sent again, because a rating is safe to repeat.

### S4. Change data offline

**Goal:** add a song to a playlist on the underground.

**Patterns:**
- outbox;
- offline gate;
- projection;
- "never invisible".

```mermaid
sequenceDiagram
    actor User
    participant B as PlaylistMetadataBridge
    participant PO as PlaylistMetadataOutbox
    participant DB as Room
    participant OM as OfflineMode
    User->>B: Add to playlist
    B->>PO: enqueue track change for the active server and epoch
    PO->>DB: outbox row and pending tracks projection
    B-->>User: Saved on this device, waiting to be sent
    PO->>OM: requestOutboxWork checks current()
    OM-->>PO: offline, nothing sent, no attempt, no wake-up
    DB-->>User: playlist page shows the track as pending, count is 1
```

**Outcome:** the playlist shows the track at once, and "Changes waiting to sync (1)" appears. Delivery waits for S6.

**If the answer is unclear later:** a track write is not safe to repeat, so it is never resent and never reconciled by itself. A lost answer (no answer, a server error) makes the row `conflict`, and the playlist page offers **Use server version** or **Apply my edit** after a fresh complete read ([§7.7](#77-fences-and-guarantees)). Only a name or visibility change, a deletion and the generic kinds go to `uncertain` and are reconciled by a fresh read. A server refusal ends in `refused` ("Not accepted", with Retry and Discard).

### S5. Lose connectivity during an operation

**Goal:** a library pass runs while the server's link dies.

**Patterns:**
- evidence-based detection;
- single-flight probe;
- reachability check (server marked unreachable).

```mermaid
sequenceDiagram
    participant Sync as Synchronizer
    participant IC as ServerReachabilityInterceptor
    participant RS as ServerReachability
    participant Srv as Server
    participant UI as Screens
    Sync->>IC: request
    IC->>Srv: request
    Srv--xIC: read timeout, mid-exchange
    IC->>RS: suspect
    Note over IC,RS: not evidence, start one confirming probe at most every 30 s
    RS->>Srv: BACKGROUND ping
    Srv--xRS: connection refused
    RS->>RS: UNREACHABLE, cause REFUSED
    RS-->>UI: offline mode, chip, saved data stays, no Couldn't update
```

**Playback at the same moment:** a song that has no copy on the phone and is requested while the app is offline pauses at once. A playing song whose server goes silent is reconnected for up to 12 s, then pauses (`PlaybackRecovery`). Either way the message bar says "You're offline. Couldn't play this song." with Retry, and the queue is not skipped ([§8.1](#81-playback)).

### S6. Reconnect and deliver pending changes

**Goal:** Wi-Fi returns after S4.

**Patterns:**
- monotonic reconnect counter;
- outbox;
- revalidation.

```mermaid
sequenceDiagram
    participant CM as ConnectivityMonitor
    participant RS as ServerReachability
    participant RC as ReconnectCounter
    participant LR as LibraryRuntime
    participant RV as ReconnectRevalidator and ReconnectGate
    participant OB as Outboxes
    participant Srv as Server
    CM->>RS: network changed
    RS->>Srv: one BACKGROUND probe after 1.5 s
    Srv-->>RS: answer
    RS->>RC: REACHABLE, count plus one
    par deliver changes
        RC->>LR: reconnect
        LR->>OB: make backed-off rows due, likes, outbox, plays, downloads
        OB->>Srv: queued track change, then other changes
        Srv-->>OB: ok, revision confirmed
    and refresh screens
        RC->>RV: reconnect
        RV->>Srv: observed keys, failed ones forced
    end
```

**Outcome:** the chip clears, failed sections reload, and the pending count drops to 0.

**Order:** the playlist change is checked against a fresh complete track list before the write.

### S7. A sync conflict and a sign-in failure

**Goal:** the play queue was changed on another device while the phone was offline.

**Patterns:**
- reconciliation by authoritative read;
- state machine;
- attention messages.

```mermaid
sequenceDiagram
    actor User
    participant OP as OutboxProcessor
    participant QO as QueueSnapshotOutbox
    participant Srv as Server
    participant AP as AttentionPrompts
    OP->>QO: send the latest snapshot
    QO->>Srv: getPlayQueue, fresh
    Srv-->>QO: queue differs from the baseline
    QO-->>OP: conflict
    OP->>AP: conflict row, once per revision
    AP-->>User: Saved queue changed, Review
    alt Keep this device
        User->>QO: check the server copy again, then upload the phone's queue
    else Keep server copy
        User->>QO: discard the snapshot, playback continues
    end
```

**Sign-in variant:** a write answered 401 moves its row to `auth` and sets "Sign in needed". After the user signs in again, `OutboxAuthResume` resumes the row ([§7.6](#76-sign-in-pause-and-resume)).

**Gateway variant:** a proxy answering 502 keeps the app online. The rows retry on the wake-up for about 45 minutes, then wait. The first 2xx after the outage delivers them (`gatewayCleared`).

### S8. Use a feature outside the architecture

**Goal:** create a share link while the server is away.

**Patterns:** none; this is a direct request (strategy F).

```mermaid
sequenceDiagram
    actor User
    participant SR as SharingRepository
    participant Srv as Server
    participant FB as LegacyActionMessages
    User->>SR: Share
    SR->>Srv: createShare, no-store, not queued
    Srv--xSR: no connection
    SR->>FB: failure
    FB-->>User: offline text, nothing saved
```

**Outcome:** nothing is queued; the user retries later.

**Other excluded operations:**
- **Load queue:** says it can't be loaded offline.
- **Instant mix from the notification:** refused, and the queue is kept.
- **"Now playing":** lost silently ([§10.2](#102-writes)).

### S9. Pull to refresh before the app knows the server is out of reach

**Goal:** the user pulls to refresh the Library tab. The server is on a private network, for example at home. The phone is on mobile data or another Wi-Fi, so it cannot reach the server.

**Starting point:** the app does not yet know that the server is out of reach. Its reachability is one of:
- `UNKNOWN`: a new process, or a server switch, before any request has failed;
- still `REACHABLE`: the phone left the home Wi-Fi while the app was in use. A network change probes only while the server is `UNREACHABLE` ([§5.4](#54-pings)).

Either way, offline mode is false and the chip shows nothing.

**Patterns:**
- offline only on evidence;
- the step before a pull;
- one pull controller per screen;
- shared screen states.

```mermaid
sequenceDiagram
    actor User
    participant VM as LibraryViewModel and PullController
    participant MR as ManualRefresh
    participant Sync as Forced passes
    participant IC as ServerReachabilityInterceptor
    participant RS as ServerReachability
    participant Srv as Server on the private network
    Note over RS: UNKNOWN, or REACHABLE from before, so the app counts as online
    User->>VM: pull on Library
    VM->>MR: prepare
    MR-->>VM: the device has a network
    VM->>Sync: albums, artists, genres, playlists, music folders in parallel
    Sync->>IC: requests
    IC-xSrv: connect attempts
    Note over IC,Srv: a private name fails at once, a private address can wait for the 10 s connect timeout
    IC->>RS: connect-phase failure, UNREACHABLE with its cause
    Note over VM,User: at 3 s at the latest the spinner stops
    Sync-->>VM: each part ends without an answer
    VM-->>User: message bar, Can't reach the server, Try again
    RS-->>User: after 1.5 s, the chip and the sheet say the server isn't answering
```

1. The pull reshuffles the Library samples from saved data at once. Then it asks `ManualRefresh`, which answers at once that the phone has a network.
2. The pull starts its parts in parallel:
   - the album catalogue, the artist index, the genres and the playlists;
   - the music folders too, when "Show music directories" is on.

   Each one sends its request.
3. The private address cannot be reached from this network. How long the failure takes depends on the network:
   - a private host name that does not resolve fails at once (`HOST_NOT_FOUND`);
   - a refused connection or no route also fails at once;
   - an address whose packets are dropped fails after the client's 10 s connect timeout (`RetrofitClient.CONNECT_TIMEOUT_SECONDS`).

   All of these are connect-phase evidence, so the interceptor marks the server `UNREACHABLE` with the cause ([§5.2](#52-reachability-and-evidence)). No confirming probe is needed.
4. Each part ends as unanswered, with its cause. The mark does not hold back the pull's later requests, such as the first album page after the scan status.
5. When the last part has ended, the bar says why, with **Try again**: "Can't find the server", "Can't reach the server" or another row of [§6.3](#pull-to-refresh). The pull got no answer, so it delivers no pending changes.
6. The screen states follow offline mode ([§6.4](#64-screen-states)):
   - sections with saved items show them with no "Couldn't update";
   - empty sections show "No content" when known empty, else the offline text.
7. After the chip's 1.5 s debounce (`OfflineChipDebounce`), the chip shows offline. The sheet says "*name* isn't answering", or "Can't find *name*" for a name that does not resolve, with **Try again**.

**On Home:** Continue listening's bookmark read is one more part. It sends its request outside the server's commit lock, so it does not delay the other parts' commits.

**The next pull:** the server is now `UNREACHABLE`. The pull sends its content requests again, with no probe. They fail as before, and the bar says so again.

**Recovery:** when the phone joins the home Wi-Fi, the network-change probe finds the server after 1.5 s. The app is back online and S6 follows.

### S10. A radio change and an unclear server answer

**Goal:** the user adds a radio station. The server, or a proxy in front of it, answers the station list with something that is not a normal list.

**Patterns:** Outbox (generic kind), evidence-based capability ([API client §8](API_CLIENT_ARCHITECTURE.md#8-knowing-the-server)), fresh read before a write, Adapter (`RadioOutboxBridge`).

```mermaid
sequenceDiagram
    actor User
    participant RR as RadioRepository
    participant OB as RadioOutbox
    participant Srv as Server
    User->>RR: Save station
    RR->>OB: refused only if NOT_SUPPORTED, else saved in outbox
    OB->>Srv: getInternetRadioStations (fresh read)
    Srv-->>OB: unclear answer
    OB->>OB: row waits with a reason, nothing sent
    alt User chooses Keep on this device
        OB->>OB: local station added, row and mapping removed
    else The list answers normally later
        User->>RR: pull to refresh, or a trigger of 7.3
        RR->>OB: waiting radio changes made due at once
        OB->>Srv: createInternetRadioStation
    end
```

| Answer to the list read | Row | What the station row says |
| --- | --- | --- |
| Normal list | Delivered | (see S4 and S6) |
| Sign-in refused (401, error 40, 41, 42, 44) | `auth` | Sign-in needed |
| Error 50 (also under 401 or 403) | `refused`, reason permission only if the change was never sent | Not allowed, when never sent |
| Refused: 403 without a specific code, another 4xx, error 10, 20, 30, 43, 60 | `refused` | "The server refused to list its radio stations. Nothing was sent.", when the change was never sent |
| No answer | `retry`, reason unreachable | Waiting to sync |
| Any other bad answer (404, 408, 410, 421, 425, 429, a redirect, error 0, 5xx, not a Subsonic answer, an `ok` without a usable list) | `retry`, reason server problem | "Server isn’t answering, will try again", with Discard and, for a new station that was never dispatched, **Keep on this device** |
| `NOT_SUPPORTED` before the read | `refused`, reason not supported | Not supported |

- **A change that may have arrived** is not refused by those two rows: it becomes `uncertain` ([7.5](#75-how-an-answer-is-classified)).
- **Reasons** are kept in the row payload (`RadioDeliveryReason`), never a server message. A change that was never sent is never described as rejected by the server; a refusal after sending says "refused by the server".
- **Write answers** follow [7.5](#75-how-an-answer-is-classified): an unknown one is `uncertain`; a create then looks for a candidate in a fresh list and is never re-sent by itself; an update or a delete is reconciled against a fresh list.
- **Keep on this device** (`RadioOutbox.keepOnDevice`, rule in `RadioKeepOnDevice.allowed`) applies to a new station that no attempt can have created: waiting for sign-in, waiting on a server problem (only while the create was provably never dispatched: a dispatched create, or one saved by an older version, may have been created by the attempt that was sent), or `refused` when it was never sent or the refusal guarantees no effect (not allowed after sending, refused after sending). A `refused` row that was sent and has no reason is not eligible. In the server's commit fence and one transaction it reuses an identical local station or adds one, and removes the row and its mapping. It is never offered for `sending`, `uncertain` or `conflict`, for updates or for deletions.
- **Edits and deletions** waiting for sign-in or on a server problem show that status and card, without Keep. Six statuses stay distinct: not supported, not allowed, sign-in, server not answering, waiting, couldn't save.
- **Pull to refresh** on the Radio tab requests the station list again, and on a usable list the waiting radio changes become due at once (`OutboxDao.makeKindRetryDue`). Every load of the tab sends `no-cache`, so online it asks the server. Without a device network nothing is sent. An answer of the HTTP cache alone is a failure and the saved stations show. The tab records support, and releases waiting changes, only for a usable list ([§6.2](#when-an-answer-replaces-saved-data)). Opening the tab asks the server while the app is online, unless a request is already running or the tab already holds a successful answer from the same session (the activity-scoped `RadioViewModel.loadInternetRadioStations`); after a failed load, every visit asks again. Within an automatic load, the request is skipped only when the list is `NOT_SUPPORTED`. A failed pull keeps its usual feedback. The app remembers nothing about earlier failures of the list and never uses them to skip a request. The retry policy is unchanged ([§7.4](#74-retry-and-wake-up)).
- **When the server's list cannot be loaded** (it keeps failing, or answers with something that is not a list):
  - *Radio tab:* it shows the saved stations at once. When an automatic load fails while online, a calm notice follows: "This server’s radio stations aren’t available right now. Showing the stations saved on this phone.", instead of "Couldn't update". With none saved, only "This server’s radio stations aren’t available right now." appears. Offline, the offline states speak instead.
  - *Delivery:* queued radio changes use the outbox's existing backoff and wake-up cap ([§7.4](#74-retry-and-wake-up)). On a server problem, an LMS (Lightweight Music Server) included, the change waits with "Server isn’t answering, will try again" and offers **Keep on this device** (for a new station, under the rule above) and **Discard**.
  - *Uncertain create:* never re-sent automatically. A create that was never dispatched is not uncertain: it is sent when delivery next runs, also after a process death.
  - *Android Auto:* one request per browse. A server failure of the list shows the saved stations, or an empty successful list when none are saved, instead of an error. A refused sign-in and a missing network keep their existing handling. A usable list in the car's read records support, for the server that was asked; an `ok` without one shows the saved stations.
- **Add or edit when `NOT_SUPPORTED`:** nothing is saved. The message for an add points to "Save to: Local"; the message for an edit does not.

**Outcome:** a change is never lost or refused because of an unclear answer or a failing list; it waits, says why, and is sent when the server answers normally.

## 12. Architectural decisions

Decisions are recorded in the [ADR index](decisions/README.md), each with a status. The tests for each decision are in the [regression coverage](../testing/REGRESSION_COVERAGE.md).

Code comments cite ids of planning documents removed from the tree (D-1…D-6, OD-3, OUX-…, COR-…, SCR-17, SYNC-003, ARCH-004). These documents, the offline UX plans among them, are not published.

Decisions that no ADR contains:

| Decision | Where it is recorded |
| --- | --- |
| A partial track list is never the album | `AlbumDetail` KDoc (D-3) |
| Ratings live only in `user_item_state` | [§4.1](#41-stores), `M/database/userstate/` |

## 13. Open inconsistencies

These comments disagree with the code. The code is right.

| Comment | Statement | Code |
| --- | --- | --- |
| `AttentionPrompts` KDoc | A restart never repeats a message | An open queue conflict repeats after a restart if its revision moved |
| `FavoriteOutboxWorker` KDoc | Enqueued by `starLater` | Never enqueued |
| `SavedSongListStore` KDoc | Holds Discovery | Also holds playlist snapshots and "missing" markers |

## 14. Glossary

| Term | Meaning in Cithara |
| --- | --- |
| Active server | The saved server in use. Only its data is shown and only its changes are delivered. |
| ADR | Architecture Decision Record: one accepted decision with its invariants ([index](decisions/README.md)). |
| Baseline (queue) | The last server queue the phone synced with. A server queue that differs from it means a conflict. |
| Counted reconnect | One rise of the reconnect count: the app left offline mode. |
| Effective rating | The rating shown: the pending one while queued and not refused, else the confirmed one. |
| Epoch | Per-server counter, advanced by purges. Work captures it and commits only if it is unchanged. |
| Fence | The check, under the server's lock, that the epoch is current before a commit or delivery. |
| Forced pass | A pass that ignores freshness and cooldown. A pull is one; offline mode holds back only those of the app ([§6.2](#62-a-revalidation-pass)). |
| Gateway error | See [§5.3](#53-server-conditions-and-sign-in). The server is not offline. |
| HTTP cache | OkHttp's response cache. It serves network-only lists while offline. |
| Known empty | A list whose last server answer was empty, so offline it says "No content". |
| LAN-only Wi-Fi | Wi-Fi without internet that reaches a home server. Android never validates it. |
| Offline mode | No usable network, or the active server `UNREACHABLE`. |
| Outbox | A saved queue of changes waiting for delivery to their server. |
| Pass | One attempt to refresh one resource. |
| Ping | Subsonic's `ping` request. Sent on the events of [§5.4](#54-pings) and before a play report, never on a timer. |
| Probe | A `ping` tagged as a reachability probe: `BACKGROUND` (≤ 10 s) or `USER` (12 s). Its failure marks the server unreachable. |
| Projection | The phone's view of a pending change, shown before the server confirms it. |
| Reconcile | Compare an uncertain change with fresh server data to decide whether it took effect. |
| Revision | The id of one saved version of a change. Acknowledgements apply to one revision only. |
| Single-flight | Concurrent callers of the same work share one execution. |
| SSOT | Single source of truth. |
| Stale-while-revalidate (SWR) | Show saved data at once and refresh it in the background when due. |
| Sync key | `(server, resource, scope)`: the unit of single-flight and freshness. |
| Uncertain | A write that may have taken effect, without proof. |
| Usable network | A default network with `NET_CAPABILITY_INTERNET`, validated or not. |
| Wake-up | The one delayed `outbox-held-retry` job: probe, then deliver or postpone. |
