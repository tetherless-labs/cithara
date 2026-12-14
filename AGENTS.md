# AGENTS.md — Cithara engineering guide

This file applies to the whole repository. It is the working contract for the maintainer and coding agents: keep it focused on durable rules, and update it whenever the build, test topology, database, or release process changes.

## Project at a glance

Cithara is a native Android client for Subsonic and OpenSubsonic music servers. It is an offline-first application written in Kotlin and Java, with Room for persistence, Retrofit/OkHttp for API traffic, Media3 for playback, Glide for artwork, Material components, and some Compose UI.

The namespace is `com.gesaracino.cithara`. There are three product flavours:

| Flavour | Application ID | Distribution | Google features |
| --- | --- | --- | --- |
| `full` | `com.gesaracino.cithara` | GitHub APK | Android Auto and Cast |
| `libre` | `com.gesaracino.cithara.libre` | F-Droid/IzzyOnDroid-compatible APK | None |
| `play` | `com.gesaracino.cithara.play` | Google Play app bundle | Android Auto and Cast |

Debug builds append `.debug`. The `play` source set reuses `src/full` Java, Kotlin, and resources; do not duplicate Full-only code under a separate Play directory.

The current build baseline is:

- Gradle 9.8.0 and Android Gradle Plugin 9.2.1;
- Java 21 through the Foojay toolchain resolver;
- AGP built-in Kotlin 2.3.21; `:app` does not apply `kotlin-android`;
- compile/target SDK 37, minimum SDK 24, Build Tools 36.1.0;
- Room 2.8.5 through javac annotation processing, not KSP or KAPT;
- database schema version 35.

Treat `app/build.gradle`, `gradle/libs.versions.toml`, and `AppDatabase.java` as the source of truth when these values change.

## Repository map

| Path | Purpose |
| --- | --- |
| `app/src/main` | Shared production code and resources |
| `app/src/full` | Android Auto and Cast implementation used by Full and Play |
| `app/src/libre` | Free-software-only replacements |
| `app/src/test` and `app/src/test<Flavor>` | JVM and Robolectric tests |
| `app/src/sharedTest` | Room and repository tests compiled into both JVM and device suites |
| `app/src/androidTest` and `androidTest<Flavor>` | Device-only tests |
| `app/schemas` | Committed Room schema history |
| `docs/architecture` | Current API-client and offline-first architecture descriptions |
| `docs/api` | Protocol assessment, compatibility matrix, fixtures, and test plans |
| `tools/api-compat` | Docker-backed real-server integration environment |
| `fastlane/metadata` | Store descriptions, screenshots, and release notes |
| `.github/workflows` | CI, server-integration, and offline-suite automation; official releases are built in the private release repository (see the CI/CD architecture) |

Start broad architecture work with:

- `docs/architecture/OFFLINE_FIRST.md` for persistence, sync, offline state and pings, outboxes and pending changes, screen states, and where offline-first applies;
- `docs/architecture/API_CLIENT_ARCHITECTURE.md` for authentication, API calls, media URLs, server profiles, and response classification;
- `docs/architecture/CI_CD_ARCHITECTURE.md` for CI workflows, version tags, and security boundaries of this repository.

## Working rules

1. Inspect `git status` before editing. The worktree may contain user changes; preserve unrelated edits and untracked files.
2. Read the relevant production code, tests, and architecture document before changing behaviour. Documentation is guidance; executable code and tests decide current behaviour when they disagree.
3. Make the narrowest coherent change. Do not combine opportunistic refactors with a bug fix or feature.
4. New feature code is Kotlin. Convert Java only when the task requires it, and keep a conversion separate from behavioural changes.
5. Add or update tests for observable behaviour. Prefer fakes and deterministic clocks/dispatchers over mocks.
6. Update the README, architecture documents, compatibility evidence, and `CHANGELOG.md` when the public contract changes.
7. Never commit credentials, tokens, private headers, real server addresses, raw Subsonic request URLs, personal library data, signing material, or unsanitised logs.
8. Keep GPL-3.0 licensing, copyright notices, and repository history intact. Do not remove compatibility code merely because it contains an old on-disk format or URI scheme.

## Common commands

```bash
# Debug builds
./gradlew assembleFullDebug
./gradlew assembleLibreDebug
./gradlew assemblePlayDebug

# Release artifacts, as built by CI
./gradlew assembleFullRelease
./gradlew assembleLibreRelease
./gradlew bundlePlayRelease

# Unit/Robolectric tests
./gradlew testFullDebugUnitTest
./gradlew testLibreDebugUnitTest
./gradlew testPlayDebugUnitTest

# Lint: run one flavour/variant per local invocation when possible
./gradlew lintFullDebug
./gradlew lintLibreDebug
./gradlew lintPlayDebug

# The pull-request CI gate
./gradlew check
```

Release builds enable R8 and resource shrinking. APKs are universal rather than per-ABI. Mapping files live under `app/build/outputs/mapping/<variant>/`.

## Architecture invariants

### Dependency and lifecycle boundaries

- There is no dependency-injection framework. Pass repositories, stores, scopes, clocks, and dispatchers through constructors, with production defaults where Java call sites need them.
- Long-lived work uses `AppCoroutines.applicationScope`. Never use `GlobalScope`.
- Components that do I/O or background computation receive a `DispatcherProvider`; do not hard-code `Dispatchers.IO`, `Default`, or `Main` in testable components.
- `LibraryRuntime.start`, called last from `App.onCreate` in the main process, is the only process-start hook. Do not add another process-wide collector elsewhere.
- `ActiveServer` is lazy and requires `App.getContext()`. Do not touch it from static initialisers or before `App.onCreate`.
- New library code reads the active server through `ActiveServer`, not `Preferences.getServerId()`.

### Kotlin and Java interop

- Kotlin callers use `Flow` and `suspend` APIs. Java callers receive `LiveData` and non-suspending trigger methods; do not expose coroutine primitives directly to Java screens.
- Kotlin ViewModels use `viewModelScope`. Long-lived observable state normally uses `stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), initial)`.
- Code referencing Media3 `@UnstableApi` types must opt in explicitly.
- Do not mutate lists or models emitted by repositories. Copy before sorting, shuffling, or decorating them.

### Server and network boundaries

- Server-scoped sync clients come from `LibraryRemoteDataSourceFactory.forServer(serverId)`. Do not use the mutable session client for captured background work.
- `ApiOutcome` and the library `RemoteResult`/`RemoteError` types classify answers. Persist stable error codes only—never raw exception messages or request URLs.
- Put server-specific workarounds in `ServerPolicies`; do not scatter comparisons of server type through repositories or UI code.
- Capability checks and OpenSubsonic extension checks belong in the profile/capability layer.
- Custom headers and client certificates are server-scoped. Never forward server headers to radio streams, artwork CDNs, redirects on another origin, or unrelated hosts.
- Credentials appear in parts of the Subsonic protocol. Redact usernames, passwords, tokens, salts, API keys, `Location`, and complete media URLs from logs and test evidence.
- Cover-art cache keys remain `cover|serverId|id|size`. Streaming and API cache keys must not include credentials.
- Do not add automatic newest-album fingerprint checks for server-library replacement. Server switches select the other server's saved partition. Changing a server's address or username identifies a different library and purges only that server's saved library data; deleting a server uses the same server-scoped purge path, which also clears that server's lyrics and saved queue. Downloads are not part of that purge: they survive an address or user change and are deleted only with the server itself (`ServerRepository.DeleteThreadSafe` through `DownloadUtil.removeServerDownloads`). Cached reads and writes must capture the server change epoch and use its atomic delivery/commit fence, and the purge gate must stay closed through deletion. Continue Listening points are per server, with pending local uploads preserved until an authoritative fresh bookmark answer resolves them. Use the registered `ReconnectRevalidator`s and screen `ReconnectGate`s for reconnect handling.

## Offline-first data rules

Room is the source shown by cached screens. Network refreshes update Room; failures retain the saved copy.

- Every `library_*` primary key starts with `server_id`; DAO methods take `serverId` first.
- Library tables have no foreign keys to the `server` table. `LibraryCacheCleaner` and `LibraryMaintenanceDao.purgeServer` own server deletion.
- Address or username changes identify a different library and purge only that server's cache. Downloads are kept through such a change.
- Downloads, lyrics and the saved queue are also keyed by `server_id`. Downloads are shown and used only for the active server. Lyrics and the saved queue go with the library purge. Downloads are deleted when the server is deleted, by `ServerRepository.DeleteThreadSafe` through `DownloadUtil.removeServerDownloads`, not by the library purge.
- Ratings live only in `user_item_state` (key `server_id`, `item_type`, `item_id`: confirmed `rating`, `rating_confirmed_at`, `pending_rating`). Read them through the `effective_rating` view: the pending value while one is queued, the confirmed one when nothing is queued or the queued write was refused. `library_song` and `library_album` have no `user_rating`. Server reads record ratings through `UserItemStateDao.recordServerRatings` with a time guard: capture `startedAt` before the first request, and an older answer never overwrites a newer acknowledgement.
- Albums, artists, and songs may be partial. Album tracks are complete only after a successful `ALBUM_DETAIL`; artist albums are complete only after `ARTIST_DETAIL`.
- Repository observation starts stale-while-revalidate work in the application scope. Let `SyncPolicy` and `SyncCoordinator` enforce TTL, cool-down, and single-flight; callers must not add independent throttles.
- A forced refresh that joins a non-forced pass must still run if the joined pass skipped. Tests that need ordering use `forcedRefreshWhenIdle` and the gate helpers in `sharedTest`.
- Queued favourites, plays, ratings, bookmark positions and deletions, share metadata edits and revocations, playlist metadata and track edits, radio station changes, podcast additions and removals, and playback queue snapshots belong to the server on which they were created. Only their outbox processors flush them; ViewModels never flush outboxes directly. Generic outbox acknowledgements are revision-specific and commit their projections atomically under the server epoch fence.
- Playlist writes must go through the server-scoping DAO wrappers (`insertFor`, `insertAllFor`, and related methods). A raw insert can silently place a Gson model in the empty server partition.
- `library_sync_state.last_error` stores classified codes only.
- The kill switches in `LibraryFeatureFlags` are independent: albums, artists, starred data, and background work must not leak into one another's behaviour.

## Database changes

`AppDatabase` stays Java because Room is processed by javac. Kotlin entities and DAOs are supported.

Any entity, column, index, primary-key, or table change requires all of the following:

1. Bump the database version.
2. Add a migration or auto-migration specification.
3. Export and commit the new schema JSON under `app/schemas/com.gesaracino.cithara.database.AppDatabase/`.
4. Add a `MigrationTestHelper` test under `app/src/sharedTest`.
5. Pass the required specs and manual migrations through `TestDatabases`.
6. Update purge coverage and `ServerPurgeIsolationTest` for any new server-scoped table.
7. Run the migration tests on Robolectric, API 37, and API 24.

Never edit a released schema JSON. Never add blanket `fallbackToDestructiveMigration()`: only versions 1–9 and downgrades use the deliberate fallback in `AppDatabase.build()`.

Current nontrivial migrations that every raw test builder must know about:

- `PlaylistServerScopeSpec` for the v27→28 key change;
- `ChronologyServerScopeMigration` for v28→29;
- `ChronologyPlayMigration` for v32→33.

`Migration34To35Spec` (v34→35) is a plain `AutoMigrationSpec` that `AppDatabase` does not provide to Room by hand; it drops the old rating columns and deletes the old rating outbox rows. Rows of `download`, `lyrics_cache` and `queue` from 34 end up under `server_id = ''` and are never shown.

Use `TestDatabases.inMemory`, `buildProduction`, and `migrationHelper` instead of hand-building test databases. Keep `kotlinx-serialization-core` aligned at 1.8.1 for `room-testing` 2.8.5.

Before closing a database in coroutine tests, cancel and join every scope with `cancelAndJoinBlocking()`. `scope.cancel()` alone can leave a Room query running and terminate an instrumented test process.

## UI and offline-state rules

- UI decisions use `NetworkGraph.offlineMode`, which combines device connectivity and server reachability. There is no other "are we online" check: never gate a request on the device's validated internet (a LAN-only Wi-Fi is never validated).
- Device connectivity has one definition and one snapshot (`NetworkSnapshot`: transport, validated, captive portal, metered; a default network with `NET_CAPABILITY_INTERNET`). Collectors read the flow (`NetworkGraph.networkSnapshot`, `OfflineMode`; `BaseMediaService` observes it and registers no callback); a caller that asks at a moment reads `NetworkGraph.connectivitySnapshot()` (`CacheUtil.isConnected`, `DownloadUtil`, `DynamicMediaSourceFactory`, the launch notice). Do not add a new "is there a network" check, `getActiveNetworkInfo` call or network callback; WorkManager's own tracking is the only other registration. The metered-network checks (`isActiveNetworkMetered`), `MusicUtil.getActiveTransport` (the transcoding transport memo) and `QueuePreloader`'s own network test are not yet on the snapshot. Network-only reads that are in `CacheUtil.STORED_READ_OPERATIONS` are answered from the HTTP cache while the server is marked unreachable; add an operation there only if no Room copy exists.
- Sections and list screens use `SectionAvailability`, `SectionStateLiveData`, `SectionViews`, and `ScreenViews`. Do not hand-roll loading, empty, offline, or failed visibility.
- With saved data, show it. A failed online refresh adds “Couldn't update”; offline saved data needs no second notice. Without data, use Loading, No content, Couldn't update, or the one offline text “You're offline, and nothing is saved on your device yet” (`section_offline_nothing_saved`) according to the shared state machine. A list whose last answer was empty (`knownEmpty`, the fourth input of `SectionStateLiveData` and `SectionAvailability.decide`) says No content offline too; the offline text is only for a list never loaded. `SectionState.DATA_SAVED_ONLY` shows saved partial content with its own notice (screens choose it; `decide` never does), and whole screens show Loading… unless they pass `ownsLoading` to `ScreenViews.apply` for their own progress view. Sections that read only the phone (Your top songs) use `SectionStateLiveData.local` and never show the offline text.
- Whole-screen empty states use the shared illustration/text components. In-page empty sections use `SectionNotice`.
- Album, artist, and playlist pages use `PageSwipeRefreshLayout`; plain lists use `SwipeRefreshLayout`. Manual refreshes always ask the server and never clear saved content on failure.
- Reconnect handling goes through `ReconnectRevalidator` for cached flows and `ReconnectGate` for screen-owned requests. Do not add another connectivity observer.
- Use `ActionFeedback`, `AppSnackbar`, `RefreshFeedback`, and `OfflineNotice` for messages. Do not introduce ad hoc Snackbar or Toast styling.
- Themeable illustrations and placeholders use theme attributes, not fixed colours. Interactive icons need content descriptions and 48 dp touch targets.

## Playback, downloads, and background work

- Media3 owns playback. A downloaded track must remain consistent in both the Room `download` row and Media3's download index. Both carry the server: the Room key is `(server_id, id)` and Media3's request id is `<serverId>|<songId>` (`util/DownloadIds.kt`).
- A stream or download that receives a Subsonic error body must fail through the media-response guard; error text must never enter an audio or artwork cache.
- Downloads that may run have no Media3 or WorkManager network requirement: Media3's `NETWORK` and `NETWORK_UNMETERED` and WorkManager's `CONNECTED` and `UNMETERED` all need a validated network, which a LAN-only Wi-Fi never has. `DownloadGate` holds the Media3 manager back when `DownloadRequirements.waitFor` says so (offline, sign-in needed, or Wi-Fi only on a metered network), by `DownloadRequirements.holdFor`: a wait the requirement expresses (no device network, or Wi-Fi only on a metered network) is the requirement alone (`NETWORK` or `NETWORK_UNMETERED`) with the manager resumed, because Media3 schedules the job that restarts the service after the app was killed only while it is waiting for a requirement and not paused (the design intent: on the test AVD the restart after a kill came from the system restarting the download service, and no `PlatformScheduler` job was seen; a job's network constraint also needs a validated network, so a LAN-only Wi-Fi returning after a process death starts nothing until the app runs); a wait it cannot express (a network, but the server unreachable or sign-in needed) is `pauseDownloads` with no requirement. `onServiceCreated` re-evaluates, `FolderDownloadWorker` checks the same and asks for a retry, and the counted reconnect (`DownloadUtil.onReconnect` from `LibraryRuntime`) lets them go. A transport failure keeps the row (`download_state = 0`) and Media3's failed download for a retry; only an error body the media-response guard calls final deletes it. State 0 is never "downloaded". A refusal of the credentials in place of the audio (HTTP 401 or 403, or a Subsonic error 40 to 44) is not final: the row and the failed download stay, `DownloaderManager` tells the sign-in state (`SignInSignals.onWriteNeedsAuthentication`, so "Sign in needed" shows and the gate holds the downloads), and when `signInCleared` fires, on an accepted sign-in and on a saved server form `DownloadUtil.refreshDownloadCredentials` rebuilds the queued downloads the gate held (`DownloaderManager.refreshQueuedCredentials`: same id, original `customCacheKey`, only those whose address carries stale credentials, idempotent) and sends the failed ones again; `retryFailed` rebuilds each request with the credentials then (`MediaUrlFactory.withCredentials`) and keeps the first address as `customCacheKey`, because the address is the cache key the player finds a downloaded song by (Media3 1.9.2 takes the new uri when an id is added again). `retryFailed` sends only failed entries that have a state-0 row of the server and drops the ones with no row from Media3's index. `DownloaderManager` attaches its own recording listener to the manager (completion, failure, restart, removal), so a manager built in a process the service never ran in (the retry work's) records its downloads too; the service's listener only does notifications. `DownloadGate.applyHold` pauses before it relaxes the requirement and sets a requirement before it resumes. The folder works carry no network constraint while the device has a network, and `CONNECTED` (`UNMETERED` with Wi-Fi only) while it has none, so they do not wake per song offline; `DownloadGate` moves them with `FolderDownloads.updateConstraints` on every change, and a waiting wake posts no notification.
- When a download completes, `DownloadArtwork` keeps the player-size cover of the song and of its album in Glide's cache (`cover|serverId|id|size` key, unchanged); the player falls back to the album's cover.
- A podcast episode downloads as a song download of its stream id, with `type` = `podcast` (`MappingUtil.episodeToChild`); playback looks it up by that id (`EpisodeStorage`). Song-only download queries (`DownloadDao` album, genre, year and search reads) must exclude podcast rows, so an episode never stands in for a song.
- Workers never start playback, downloads, foreground services, or expedited work.
- The five unique WorkManager jobs are:
  - `library-sync` — periodic active-server refresh;
  - `library-sync-now` — one-time catch-up;
  - `favorite-outbox` — queued favourite and generic outbox delivery (ratings, bookmarks, share edits and revocations, playlist edits, radio station changes, podcast actions, queue snapshots, and new play reports). Every request (like or other change) enqueues the same `OutboxWorker`, which flushes likes first, with `KEEP` (one worker at a time; a request that arrives while it runs makes it go round again) and capped at three attempts, after which the reconnect and start-up triggers take over. While `OfflineMode.current()` is true (no network, or the active server marked unreachable) a run sends nothing, counts no attempt, arms no wake-up and ends as success, as `runOutboxInProcess` does (COR-47; `OfflineMode` is read when the worker runs, never at app start); the like flush and the other workers' passes have the same gate, and `PlayOutboxWorker` only migrates local rows;
  - `play-outbox` — import of legacy queued plays;
  - `outbox-held-retry` — one delayed wake-up of the active server's retries (`HeldRetryWorker`, `REPLACE`, network required (`CONNECTED`, a validated network: on a LAN-only Wi-Fi neither it nor `favorite-outbox` runs, and the in-process triggers deliver), its own name so it never sits under the `KEEP` of `favorite-outbox`). At the end of an outbox pass and of a like flush it is set to the earliest of: a `retry` row below `OutboxProcessor.WAKE_UP_MAX_ATTEMPTS` (8, about 45 minutes of the 30 s to 15 min backoff), a like waiting for its delay, and a held uncertain-play retry (woken whatever its attempts, at its exact hour). A wake-up first asks the server once through the single-flight probe (`HeldRetryWakeUp`, `serverReachability.probeNow(BACKGROUND)`); only if it answers (not `UNREACHABLE`) does it request the outbox work and the like flush. If it does not, nothing else runs: due `retry` rows and likes count the attempt and move on by their next backoff (`postponeUnanswered`; the held play is left for the next wake-up or trigger), so the wake-ups follow the backoff and end at the cap. A wake-up is never armed closer than `OutboxProcessor.MIN_WAKE_UP_DELAY_MILLIS` (30 s) except the exact one-hour hold; a like's state with no row, or already past due, gives no time. Likes have the same 8-attempt cap on the same backoff as rows (`FavoriteOutcomePolicy.Budget.TRANSIENT`). It is cancelled when nothing is left. Rows that used up their attempts wait for a reconnect, an app start, "Try again", a pull-to-refresh that the server answered, a fixed server address, or a request that gets a 2xx after a recorded gateway error (`ServerReachability.gatewayCleared`, collected by `LibraryRuntime.deliverOnGatewayCleared`, at most once per 5 minutes per server; all of them end in `LibraryRuntime.deliverNow`'s delivery, except that the cleared-gateway one calls `FavoriteOutboxProcessor.onGatewayCleared` instead of `onReconnect`: it keeps the likes' attempt counts (a like below its cap is due at once, an exhausted one is sent once with `sendOnce` and keeps its count), so the wake-up's own ping that gets a 200 cannot restart the 8 attempts of a like whose writes alone get a gateway error). A 502, 503, 504, 429 or redirect never takes the app offline, so no reconnect would send them. Bounded retry of specific failed work, not reachability polling.
- Besides them, two kinds of one-off works exist for downloads, outside the `library-sync` tag: `folder-download:<serverId>|<songId>` (one per song, download folder) and `download-retry` (`DownloadRetryWork`): scheduled by a transport failure that keeps a row of the active server, `KEEP`, no network constraint, first run after 45 s, exponential backoff from 30 s, `retry` only while `runAttemptCount` is below 5 (about sixteen minutes), cancelled when the failed rows are sent again or the active server's downloads are deleted. A run with no failed rows succeeds; otherwise it probes the server through `ServerReachability.probeNow` and sends the rows again only when it answers. The runs are also counted per server across chains (`Preferences.downloadRetryRuns`, no backup, `DownloadRetryWork.MAX_RUNS` = 6): once spent no chain is scheduled and a run does nothing, until the server's next successful download, a counted reconnect (`DownloadUtil.onReconnect`; the end of the outage) or the person's own "Retry failed downloads" (`DownloadUtil.retryFailedDownloadsByUser`, off the main thread) resets it. It is bounded retry of specific failed work, not reachability polling.
- All use the `library-sync` tag. Only `BackgroundSyncController` schedules periodic and catch-up work.
- Simulate process death without `force-stop` whenever background work is under test: Android does not run jobs for a force-stopped app until the user launches it again. `adb shell am kill <applicationId>` does not end a process that runs a foreground (playback) service; use `adb shell run-as <applicationId> kill <pid>` (debug builds). `am force-stop` is acceptable only when no background work is under test.

## Tests

### Source sets

- `src/test`: ordinary JVM/Robolectric tests. Use JUnit 4, Mockito/mocking only when a small fake is not clearer, `MainDispatcherRule`, `runTest`, and `InstantTaskExecutorRule` for LiveData.
- `src/sharedTest`: database, DAO, migration, sync, purge, and repository-integration tests that run both on the JVM and on devices. Use `AndroidJUnit4`, `InstrumentationRegistry`, and `TestDatabases`.
- `src/androidTest`: tests requiring Android device behaviour, including WorkManager scheduling, real database paths, LAN, UPnP, Cast, and performance probes.

Do not remove either `java.srcDirs` or `kotlin.srcDirs` for `src/sharedTest` in `app/build.gradle`; with AGP built-in Kotlin, one without the other can silently omit Kotlin tests. Debug and androidTest variants expose Room schemas as assets; release APKs must not contain them.

### Device safety

Use the API 37 AVD `cithara_mig37` and API 24 AVD `cithara_api24a`, one at a time:

```bash
ANDROID_SERIAL=<serial> ./gradlew connectedFullDebugAndroidTest connectedLibreDebugAndroidTest
```

Always set `ANDROID_SERIAL` when a physical phone is attached. Connected tests target every attached device when it is omitted and uninstall the tested application afterwards.

Robolectric uses host SQLite and does not prove Android 7/SQLite 3.9 behaviour. Migration work is incomplete until both AVDs pass.

### Performance tests

Performance tests are opt-in and report findings instead of failing budgets:

```bash
ANDROID_SERIAL=<serial> ./gradlew connectedFullDebugAndroidTest \
  -Pandroid.testInstrumentationRunnerArguments.perf=true \
  -Pandroid.testInstrumentationRunnerArguments.package=com.gesaracino.cithara.perf
adb -s <serial> logcat -s PerfBudget
```

Use synthetic data only. Never point tests at a personal server or real account.

### Verification by change type

| Change | Minimum verification |
| --- | --- |
| Documentation/metadata only | `git diff --check`; verify relative links and referenced files |
| Kotlin/Java logic | Relevant focused tests, then the affected flavour's unit suite |
| Resources or UI | Relevant tests plus lint for each affected flavour |
| Full/Play code | Test/build both Full and Play; confirm Libre still compiles when shared code changed |
| Database/schema | Shared migration tests on JVM, API 37, and API 24 |
| WorkManager/device integration | Relevant instrumented tests with an explicit `ANDROID_SERIAL` |
| Release/build configuration | All three release tasks used by CI |
| API compatibility | Contract fixtures and the appropriate `tools/api-compat` integration suite |

Run lint variants in separate local Gradle invocations when possible; combining several variants can exhaust the configured daemon heap. Do not regenerate `app/lint-baseline.xml` casually—review every baseline deletion and new finding.

## CI and releases

The active workflows are:

- `.github/workflows/ci.yml`: runs on pushes to `main` or `development` and on pull requests opened from a branch of this repository (pull requests from forks run no job); executes `./gradlew check` and builds all release variants without signing.
- `.github/workflows/server-integration.yml`: runs the Docker-backed server suites weekly and on manual dispatch, for one server or all supported test servers.
- `.github/workflows/offline-suite.yml`: runs the offline subset of the end-to-end device suite (the cases tagged `com.gesaracino.cithara.e2e.support.OfflineSuite`) every Tuesday and on manual dispatch, on a headless `google_apis` x86_64 emulator with KVM against Docker Navidrome. The emulator comes from the SDK's own tools (`tools/api-compat/ci-emulator.sh`: `sdkmanager`, `avdmanager`, `emulator`), no third-party action; `tools/api-compat/run-e2e.sh navidrome <serial> --annotation … --fault-proxy` starts the server and runs the cases. It needs no repository secrets (accounts are generated by `init.sh` and masked in the log), has a 120-minute limit, and uploads `tools/api-compat/results/` (never `.secrets/` or `.data/`) as the artefact `offline-suite-results`. Tag a new offline case with `@OfflineSuite`; there is no retry, per case or per job.

There is no development-tag release workflow. Do not document or depend on one.

This repository has no release workflow, no signing material, and no repository secret. Signed release files are built outside it from tags on `main`. Never add keystores, signing files, or secrets to the repository or its workflows, and never print secret values. Release artefacts must identify their corresponding GPL source (the tagged commit).

## Documentation and public-repository hygiene

- `README.md` is the public overview; `CHANGELOG.md` contains user-visible changes.
- Keep screenshots under `docs/images/` and use repository-relative links.
- Update `PRIVACY_POLICY.md` and store metadata when network destinations, data storage, permissions, analytics, or distribution behaviour changes.
- Keep public names, package IDs, workflow names, release filenames, and flavour names consistent.
- Retain predecessor-format import and rejection tests unless a deliberate compatibility-breaking release removes them.
- Preserve the user's dirty worktree. Do not stage, commit, delete, or rewrite unrelated files unless the task explicitly requests it.
