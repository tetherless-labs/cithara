# Regression coverage

This file links every invariant of the [architecture decision records](../architecture/decisions/README.md) to the tests that protect it, says when those tests run, and lists what is not protected.

- **It is the only list of tests for decisions.** ADRs link here and name no tests.
- It names test classes, not methods. Checked against the code on 2026-12-23; the rows on answers, support, lists and the server profile on 2026-12-25; those on the HTTP cache on 2026-12-26; rows 001-2, 003-3, 004-2, 005-2, 007-5 and 008-1 on 2026-12-28; rows 005-2 and 007-5 again on 2026-12-29.
- **Search it** by invariant (`002-3`), gap (`RC-01`), test class or feature.

## When tests run

| Run | Starts | Runs | Does not run |
| --- | --- | --- | --- |
| **CI** ([`ci.yml`](../../.github/workflows/ci.yml)) | A push to `main` or `development`; a pull request opened, updated or reopened from a branch of this repository | JVM tests of the three flavours, lint, release builds | Real servers, devices |
| **Server integration** ([`server-integration.yml`](../../.github/workflows/server-integration.yml)) | Mondays; by hand | The `servertest` package against five real servers | Screens, devices |
| **Offline suite** ([`offline-suite.yml`](../../.github/workflows/offline-suite.yml)) | Tuesdays; by hand | Device cases tagged `@OfflineSuite`, on one emulator with Navidrome | All other device cases |
| **Local** | By hand | Everything else, see [Run by hand](#run-by-hand) | |

- CI reports after a push. It does not block one.
- A push to another branch runs no test unless a pull request is open for it. A pull request from a fork never runs one.
- A green CI run says nothing about a real server, a real device or Cast hardware.
- The offline suite has not passed on GitHub yet, so its result is not a reliable signal (RC-05).

## How to read the tables

Three independent questions.

**Runs in:** where do the tests run?

| Value | Meaning |
| --- | --- |
| `CI` | In the CI run |
| `Weekly, servers` | In the weekly server integration run |
| `Weekly, device` | In the weekly offline suite |
| `Local` | A test exists, but no workflow runs it |

**Coverage:** how much of the rule do they test?

| Value | Meaning |
| --- | --- |
| `Main cases` | The usual paths and the known ways to fail |
| `Partial` | An important case or component is missing |
| `Simulated` | With a stand-in for the real thing |
| `Review` | Cannot be tested in general. Reviews check it |

**Met today:** does the code fulfil the rule?

| Value | Meaning |
| --- | --- |
| `No known deviation` | Nobody has found a case that breaks it, which is no proof |
| `Limited` | Met, except for the known limitation or accepted exception under Limits |
| `Not verified` | Not established for every case |
| `Not met` | Broken in at least one known case |

A test that passes in CI shows only that its cases work. It does not show that the rule is met everywhere.

Unless noted, classes are JVM tests and run in CI. `E2E…` are device cases and `INTEG…` are cases on real servers.

## Coverage by decision

### ADR-001

[The phone's database is what the user sees](../architecture/decisions/ADR-001-offline-first.md)

| Invariant and scenario | Component | Tests | Runs in | Coverage | Met today | Limits |
| --- | --- | --- | --- | --- | --- | --- |
| **001-1** Saved content at once; stays when a refresh fails | Library screens | `SectionStateLiveDataTest`, `SectionAvailabilityTest`, `PlaylistPageRefreshTest`, `ListRetryTest`, `ListRetryViewModelTest`, `ShareAndPodcastListAnswerTest`, `RefreshedListsOfflineTest`, `FailedRefreshKeepsStoredListTest`, `PodcastClientCreationTest`, `HttpCacheOwnershipTest`, `HttpCacheOverlapTest`, `HttpCachePersistenceTest`; `E2E020` | CI; weekly, device | Partial | No known deviation | The JVM tests check the decision, not every screen. RC-19. Lists stored after the cache folder is emptied under a running app can be gone after the next start (`HttpCacheIsolationTest`) |
| **001-2** A failed or incomplete answer deletes nothing | List synchronizers | `AlbumCatalogueSynchronizerTest`, `AlbumListSynchronizerTest`, `ArtistIndexSynchronizerTest`, `PlaylistCatalogueSynchronizerTest`, `BookmarkSynchronizerTest`, `GenreIndexSynchronizerTest`, `StarredSynchronizerTest`, `CatalogueAnswerFormTest`, `CataloguePageRuleTest`, `SavedAlbumListAnswerFormTest`, `LibraryEmptyIndexEvidenceTest`, `LibraryEmptyIndexOrderTest`, `IncompleteTrackListTest`, `IncompleteArtistAlbumListTest`, `NullListMemberTest`, `SavedExtrasAnswerFormTest`, `RadioListAnswerFormTest`, `RadioOutboxListAnswerTest`, `BookmarkListAnswerTest`, `ListNotWholeTest`, `PlaylistUnsaidCountTest`, `PlaylistOutboxUnsaidCountTest`, `PlaylistReadTest`, `FailedRefreshKeepsStoredListTest` (the network-only lists) | CI | Partial | Not met | The stored copy of a network-only list, after a failed plain read: RC-20 |
| **001-3** Offline only on evidence, one definition | Connectivity, reachability | `ConnectivityAgreementTest`, `ServerReachabilityOkHttpTest`; `E2E020` | CI; weekly, device | Main cases | Limited | RC-09. Some parts ask Android directly, and background work needs a validated network (G-05, G-06 in [OFFLINE_FIRST §10.5](../architecture/OFFLINE_FIRST.md#105-implementation-gaps)) |
| **001-4** No polling; retries have a limit | Reachability, outbox | `OutboxRetryDueTest`; `E2E021` | CI; weekly, device | Partial | No known deviation | RC-11. "No polling" is checked by review |
| **001-5** An update keeps the data | Database | `AllVersionsMigrationTest`, `AppDatabaseMigration…Test` | CI; local | Partial | No known deviation | RC-09, RC-15 |

### ADR-002

[A change is saved with an outbox entry, then sent](../architecture/decisions/ADR-002-outgoing-changes.md)

| Invariant and scenario | Component | Tests | Runs in | Coverage | Met today | Limits |
| --- | --- | --- | --- | --- | --- | --- |
| **002-1** Saved atomically and shown before any request | Outbox, saved queue | `LossWindowTest`, `HeldDeliveryTest`, `ResumeSaveBehindReadTest`, `ResumePositionRecoveryAtStartTest`, `QueueSnapshotEditTest`, `QueueEditDurabilityTest`; `INTEG029Suite`; `E2E024` | CI; weekly, servers; local (device) | Partial | Not met | Resume positions only: see the limitation in [ADR-002](../architecture/decisions/ADR-002-outgoing-changes.md). Their tests cover the recovery at the next start, not an atomic save. RC-10, RC-17. The server is not told which entry of a repeated song is current, and LMS does not keep a saved queue in order |
| **002-2** No request under a lock that a save needs | Outbox, podcasts, radio, playlists | `HeldDeliveryTest`, `PodcastRefreshHoldsLockTest`, `ResolveCandidateHeldReadTest`, `PlaylistHeldRequestActionsTest`; `E2E022` | CI; local (device) | Main cases | No known deviation | `HeldDeliveryTest` uses a stand-in for the delivery and checks a plain outbox save, a radio station, a like and a library cache commit. RC-02 |
| **002-3** An answer applies only to the version sent | Outbox | `OutboxClaimCommitTest`, `OutboxDeliveryIsolationTest` | CI | Main cases | No known deviation | |
| **002-4** Edited while it is sent: latest intent wins | Outbox | `OutboxReplacementTest`; `INTEG029Suite` | CI; weekly, servers | Partial | No known deviation | Not found for new playlists and podcasts |
| **002-5** One owner sends and retries, with a limit | Outbox, likes, playlists | `OutboxWorkerOfflineTest`, `FavoriteOutboxProcessorTest`, `OutboxRetryDueTest`, `HeldRetryWakeUpTest` | CI | Partial | No known deviation | RC-11 |
| **002-6** Changes survive restart, process end, lost connection | Outbox | `OutboxReplacementTest`, `PlayOutboxRestartTest`, `ResumePositionRecoveryAtStartTest`; `INTEG027Suite`; `E2E014`, `E2E015`; `E2E023`, `E2E024` | CI; weekly, servers and device; local | Simulated | No known deviation | A real end of the process only by hand: RC-03 |
| **002-7** Same item in order | Outbox, playlists | `OutboxProcessorTest`, `PlaylistMetadataOutboxTest`, `PlaylistTracksOutboxTest` | CI | Partial | No known deviation | Not found: likes; a rename followed by a track change |
| **002-8** A direct operation handles its own failure | Share links, library scan, episode download on the server, now playing | `ShareCreateOutcomeTest`, `ScanRepositoryTest`, `LegacyActionMessagesTest`, `PodcastCapabilityTest`, `PlayContractTest`, `NoStoreOfflineTest` (a stored answer does not report an episode download) | CI | Partial | Not verified | RC-12 |

### ADR-003

[Unknown outcomes, refusals and late answers](../architecture/decisions/ADR-003-outcomes-and-answers.md)

| Invariant and scenario | Component | Tests | Runs in | Coverage | Met today | Limits |
| --- | --- | --- | --- | --- | --- | --- |
| **003-1** Unknown outcome is never repeated blindly | Outbox: podcasts, radio, playlists, plays | `PodcastDeliveryOutcomeTest`, `PlayReportOutboxTest`, `PlayReportOutboxWireTest`, `PlayOutboxRestartTest`, `PlayDeliveryEvidenceTest`, `PlaylistMetadataOutboxTest`, `ShareEditUnknownOutcomeTest`, `UnconfirmedChangeRefusedReadTest`, `RadioRefusalTest`, `RefreshedListsOfflineTest` (the checks of a queued share or podcast change are not stored); `INTEG027Suite`, `INTEG029Suite` | CI; weekly, servers | Partial | Not verified | Adding a podcast channel after a 503 or 303: RC-01. A play or a new playlist left waiting by an older version can be sent once more |
| **003-2** A refusal is stored; Retry and Discard | Outbox, notices | `FavoriteRefusalTest`, `OutboxDiscardTest`, `PlaylistRefusedRenameTest`, `BookmarkDeletionRefusedTest` | CI | Main cases | No known deviation | RC-16 |
| **003-3** Temporary and sign-in failures are not refusals | Answer classification | `OutboxWriteClientClassificationTest`, `OutboxWriteClientTest`, `WriteOutcomeTableTest`, `RadioClassificationAgreementTest`, `QueueReadRefusalTest`, `UnconfirmedChangeRefusedReadTest`, `LibrarySyncSignInTest`, `DownloadAnswerTest`; `E2E020` | CI; weekly, device | Main cases | Limited | A playlist track change that waits again can be ended as refused by a refused read, although it may have arrived. A 421 on a shared HTTP/2 connection is only simulated. Share edits, likes and downloads have their own rules |
| **003-4** A late answer undoes nothing newer | Likes, ratings, radio, podcasts, playlist page, folders | `StarPreservationTest`, `RatingReadGuardTest`, `RadioStaleListReadTest`, `PodcastPendingOverlayTest`, `PodcastLateAnswerTest`, `PodcastRetryAfterPullTest`, `PlaylistPageRefreshTest`, `PlaylistPageEditEndedTest`, `PlaylistPageReopenDuringPullTest`, `FolderPagesPullTest`, `PullDefectsTest` (music folders); two reads that overlap: `AnswerOrderTest`, `LatestSectionLoadTest`, `RadioStaleListReadTest`, `PlaylistRepositoryServerScopeTest` and `PlaylistRepositoryAddReadFirstTest` (what is saved) | CI | Main cases | Not met | The stored copy of a list in the HTTP cache: RC-20. RC-16 |
| **003-5** Same state and answer, same result; phone and server converge | Outbox, reconciliation | `INTEG029Suite` (it follows likes, playlists, shares, podcasts, bookmarks, the play queue, ratings and changes saved while the server cannot be reached to the state on the server, and a play queue at position 0), `RemovalNotFoundProofTest`; `QueueSnapshotOutboxTest` (a server that leaves out a position of 0) | CI; weekly, servers | Partial | Not met | The stored copy in the HTTP cache can depend on the order of arrival: RC-20. Otherwise checked by review |

### ADR-004

[Servers and accounts are kept apart](../architecture/decisions/ADR-004-server-and-account-isolation.md)

| Invariant and scenario | Component | Tests | Runs in | Coverage | Met today | Limits |
| --- | --- | --- | --- | --- | --- | --- |
| **004-1** Sent and recorded only for its own account | Outbox, playback, server editor, car lists | `OutboxDeliveryIsolationTest`, `OutboxQueueDeliveryIsolationTest`, `ServerEditFlowTest`, `ServerEditQuestionTest`, `ServerIdentityTest`, `CarListsOfTheServerInUseTest`, `QueueEditDurabilityTest` (remote control), `EditedServerPlaybackTest`; Cast: see 010-3 | CI | Main cases; Cast: simulated; car: callback level, no real car | Limited | RC-04, RC-16. An edit of the server in use that changes account or library ends the session ([OFFLINE_FIRST §4.2](../architecture/OFFLINE_FIRST.md#42-server-ownership)); its test simulates the Cast receiver and does not run the main screen. A song id that both servers listed in the car means the song of the server in use |
| **004-2** Answers for a removed library change nothing | Outbox, synchronizers | `PurgeGapPassFenceTest`, `ServerAnswerTest`, `OutboxClaimCommitTest`, `LoginFragmentTest` (sign-in answers of an ended session), `ServerProfileSurvivalTest`, `LibraryGraphArtistIndexFenceTest`, `PurgeRealPassTest` | CI | Main cases | Limited | No answer of a removed library was seen to change anything. Six library passes rely on cancel-and-join, not the epoch fence; one that starts during the deletion can record a new library as read with a part missing (G-22, [OFFLINE_FIRST §10.5](../architecture/OFFLINE_FIRST.md#105-implementation-gaps)) |
| **004-3** Saved data stays with its server and account | Database, server editor, car lists | `ServerPurgeIsolationTest`, `LibraryMaintenanceDaoTest`, `ServerEditFlowTest`, `CarListsOfTheServerInUseTest`, `EditedServerPlaybackTest`, `HttpCacheIsolationTest` (the HTTP cache, by address and user name) | CI | Partial | Not met | RC-14, RC-19. Files in a chosen folder are matched by name, across servers (see 011-3). HTTP cache entries of an edited or deleted server stay ([API client §16](../architecture/API_CLIENT_ARCHITECTURE.md#16-limits-to-know)) |
| **004-4** No secrets in logs, cache keys, evidence | Logging, caches | `RetrofitClientLoggingTest`, `MediaAddressLogAuditTest`, `ServerLogAuditTest`, `ApiCacheKeyTest`, `HttpCacheOwnershipTest` (the one-time clear runs before any client has the cache; that it removes entries with credentials is in `ApiCacheKeyTest`) | CI | Partial | Not verified | The named cases only |
| **004-5** Credentials and headers go only to their server | HTTP clients, downloads | `ServerHeadersTest`, `DownloadCredentialDestinationTest`, `MediaRedirectTest`, `MediaRedirectsTest` | CI | Partial | Not met | Verified in part. The remaining work is planned |

### ADR-005

[A pull asks the server; an automatic refresh stays quiet](../architecture/decisions/ADR-005-refresh.md)

| Invariant and scenario | Component | Tests | Runs in | Coverage | Met today | Limits |
| --- | --- | --- | --- | --- | --- | --- |
| **005-1** One pull, the content requests, once | All refreshable screens | `PullAllScreensTest` (on the 18 screens: each request once, none left to the HTTP cache, a second pull sends nothing more, nothing sent without a network, **Try again** asks only what failed), `PullRefreshFeedbackAuditTest` (every pull-to-refresh view uses the shared piece and is in that suite), `PullIsTheAttemptTest` (also to a server marked as not reachable), `PullAsksTheServerTest`, `PullControllerTest`, `PullGestureTest`, `ManualRefreshTest`, `LibraryViewModelPullRefreshTest` | CI | Main cases | No known deviation | Stand-in server only: RC-06 |
| **005-2** Spinner at most 3 s; content stays; the user learns the result | All refreshable screens | `PullAllScreensTest` (on the 18 screens: three seconds from release or tap; each outcome as one bar over saved content, or in the page with nothing saved; partial failure; the user's change; a scan; leaving and returning), `PullControllerTest`, `PullBindingTest` (bar, rotation, background, pager; the whole text of the bar is shown in every language, at normal and double font size; the bar in the lower half of a split screen), `PullScreensBehaviourTest`, `PullRealScreensTest`, `PullDefectsTest`, `FolderPagesPullTest`, `PodcastRetryAfterPullTest`, `DiscoverySectionTest`, `PlaylistPageRefreshTest` (late answers), `NoListReasonTest` | CI | Main cases | Not met | A late answer can replace a newer stored copy in the HTTP cache: RC-20. Stand-in server and virtual time only: RC-06 |
| **005-3** Automatic refresh is quiet | All refreshable screens | `PullAllScreensTest` (on the 18 screens: a failed opening, reconnect and return show no bar and no spinner; a change of the music folder while the server fails, on the screens named in RC-13), `PullRealScreensTest` (a failed periodic sync; a waiting like that is refused or not delivered), `CarReadWhilePhoneShowsAScreenTest` (a failed read by the car), `PullRefreshFeedbackAuditTest` (only the shared piece can show a pull's message), `AutomaticRefreshWaitsTest`, `PullScreensBehaviourTest`, `OfflineNoticeAuditTest` | CI | Partial | No known deviation | RC-13 |

### ADR-006

[No circuit breaker](../architecture/decisions/ADR-006-no-circuit-breaker.md)

| Invariant and scenario | Component | Tests | Runs in | Coverage | Met today | Limits |
| --- | --- | --- | --- | --- | --- | --- |
| **006-1** No stored state holds requests back | Capabilities, reachability | `DevelopmentProfileCompatibilityTest`, `RadioAmbiguousAnswerRegressionTest`, `OperationCapabilitiesTest`, `AnswerIsNeverNotSupportedTest` | CI | Partial | No known deviation | The return of a breaker is checked by review |
| **006-2** Limits of the reachability check | Reachability | `ServerReachabilityTest`, `PullIsTheAttemptTest`, `ManualRefreshTest` (no probe and no wait before a pull), `AutomaticRefreshWaitsTest` (the app's own refreshes wait), `PlayServerCheckTest` | CI | Partial | No known deviation | "In memory only" and "no failure count": by review. A pull while the server is marked as not reachable is not checked on a device: RC-06 |

### ADR-007

[Subsonic 1.16.1, five servers, support on evidence](../architecture/decisions/ADR-007-servers-and-capabilities.md)

| Invariant and scenario | Component | Tests | Runs in | Coverage | Met today | Limits |
| --- | --- | --- | --- | --- | --- | --- |
| **007-1** Documented operations of 1.16.1 | API client | `ProtocolVersionTest`, the `…RequestTest` classes; `servertest` | CI; weekly, servers | Main cases | No known deviation | Podcast episode download on the phone: see 008-1 |
| **007-2** Extensions only when declared | API client, lyrics, seeking | `WriteTransportTest`, `PlayerLyricsFetchTest`, `OpenSubsonicExtensionsUtilTest`, `StreamSeekPolicyTest` | CI | Partial | No known deviation | Not checked for every extension |
| **007-3** "Not supported" only on conclusive evidence | Capabilities | `OperationCapabilitiesTest`, `RadioAmbiguousAnswerRegressionTest`, `AnswerIsNeverNotSupportedTest`, `UnsupportedOperationContractTest` | CI | Main cases | No known deviation | No documented server limit is declared today |
| **007-4** Server differences in one place, with evidence | Server rules | `ServerPoliciesTest`, `ServerPolicyEvidenceTest` | CI | Main cases | Limited | One rule has no recorded evidence yet |
| **007-5** Works with the five servers | API client, outbox | `servertest`; with Gonic's recorded empty podcast lists, `ShareAndPodcastListAnswerTest`, `FailedRefreshKeepsStoredListTest`, `RemovalNotFoundProofTest`, `CarCapabilityAndCoverTest`; `SanitizerTest` (a recording keeps a member sent as `null`) | CI; weekly, servers | Main cases | Limited | A problem can stay unseen for a week. Known defects of single servers ([upstream issues](../api/upstream-issues/README.md)); LMS refuses a podcast episode download to the phone (008-1), and its decade song list can be incomplete or empty |

### ADR-008

[Documented behaviour only](../architecture/decisions/ADR-008-documented-behaviour.md)

| Invariant and scenario | Component | Tests | Runs in | Coverage | Met today | Limits |
| --- | --- | --- | --- | --- | --- | --- |
| **008-1** Nothing relies on undocumented behaviour | Whole app | For Media3: the `Media3…ContractTest` classes | CI, for Media3 | Review | Not met | Known deviation: podcast episode download on the phone. LMS refuses it |
| **008-2** Known library defects stay visible | Media3 | The Media3 contract tests and their report in CI | CI | Main cases | No known deviation | |
| **008-3** A Media3 upgrade ends with the revalidation | Media3 | `Media3AndroidAutoValidationTest` | CI | Main cases | No known deviation | It compares versions with a record edited by hand |

### ADR-009

[One event, one message in the car](../architecture/decisions/ADR-009-media-session-and-car-messages.md)

| Invariant and scenario | Component | Tests | Runs in | Coverage | Met today | Limits |
| --- | --- | --- | --- | --- | --- | --- |
| **009-1** One message, code by meaning | Media session, notices | `SessionNoticesTest`, `CarNoticeSourceAuditTest` | CI | Main cases | No known deviation | |
| **009-2** Documented route; controls stay | Media session, notices | `NoSessionPlaybackExceptionAuditTest`, `NoticeRoutingBehaviourTest`, `Media3FatalErrorDeliveryContractTest`; `NoticeRoutingPlatformTest` (device) | CI; local (device) | Main cases | No known deviation | A real car: by hand |
| **009-3** Only the needed data in a message | Media session, notices | `CarErrorTextPlayerDataMinimizationTest`, `CarServerNameTest`, `CarServerNameAddressTest`, `AddressLikeNameTest` | CI | Partial | Not verified | The extra fields of a sign-in notice are not checked. The check that a server name is not an address reads only the text |
| **009-4** Audio session id of the player in use | Media session, equalizer | `Media3AudioSessionIdContractTest` | CI | Main cases | Limited | Known Media3 defect: after a change of player a controller can report no id. Three cases show it and are reported apart |

### ADR-010

[One owner of playback](../architecture/decisions/ADR-010-playback-ownership.md)

| Invariant and scenario | Component | Tests | Runs in | Coverage | Met today | Limits |
| --- | --- | --- | --- | --- | --- | --- |
| **010-1** Only the player in use saves positions | Media service, Cast | `MediaServiceHandBackTest`, `CastPartialQueueHandBackTest` | CI | Simulated | No known deviation | RC-04 |
| **010-2** One play, one history entry; finished stays finished | Media service, history, bookmarks | `MediaServiceHandBackTest`, `ResumeClearDurabilityTest`, `ResumePointServerTest`, `PlayReportOutboxTest`, `PlayReportOutboxWireTest`, `QueueEditDurabilityTest`; `INTEG029Suite` | CI; weekly, servers | Partial | Limited | A play that an older version left waiting can be counted twice on the server after the update. Gonic also counts a "now playing" notice as a play ([known server defect](../api/upstream-issues/gonic-1-now-playing-counts-as-play.md)) |
| **010-3** Nothing recorded for an unverified item; a foreign queue replaces nothing | Cast, queue screen, "Undo", remote control | `CastAccountIsolationTest`, `CastAccountSequencesTest`, `CastUndoAfterAccountChangeTest`, `CastMediaItemConverterTest`, `CastResumedSessionTest`, `CastPartialQueueHandBackTest`, `CastSavedQueueReturnTest`, `QueueEditOnAnotherQueueTest`, `QueueEditDurabilityTest`, `EditedServerPlaybackTest`, `ItemActionFeedbackTest`, `SavedQueueOfferTest`, `CarListsOfTheServerInUseTest` | CI | Simulated | Limited | RC-04, RC-17. Not tested: a real receiver; a restart of the app (the bar with "Undo" is only in memory); the main screen, which these tests do not run (for late work they call its methods, some with a stand-in for the screen). "Undo" can still save another account's ids in the case named in [ADR-010](../architecture/decisions/ADR-010-playback-ownership.md) |
| **010-4** Offline, a missing song stops playback | Media service | `StoredCopyFallbackTest`; `E2E021` | CI; weekly, device | Partial | No known deviation | No JVM test that the service keeps the queue. The device case does not check the position |
| **010-5** Recovery is limited; nothing starts by itself | Media service | `PlaybackRecoveryTest`; `E2E013`, `E2E018` | CI; weekly, device | Main cases | No known deviation | |

### ADR-011

[Downloads work without internet and belong to their server](../architecture/decisions/ADR-011-downloads.md)

| Invariant and scenario | Component | Tests | Runs in | Coverage | Met today | Limits |
| --- | --- | --- | --- | --- | --- | --- |
| **011-1** Not blocked only because internet is missing | Downloads | `DownloadRequirementsTest` | CI | Main cases | No known deviation | |
| **011-2** Kept after connection and sign-in failures; no error answer stored | Downloads, cover cache | `DownloaderManagerRequestIdTest`, `MediaResponseGuardTest`, `DownloadCredentialDestinationTest`, `MediaHttpPathTest` (ranges, resume, time-outs of the connection), `DownloadAnswerTest`; `E2E018` | CI; weekly, device | Main cases | Not verified | RC-05. Not checked for every error code a server can put into a stream |
| **011-3** Belongs to its server and account | Downloads, server editor | `DownloadServerKeyTest`, `ServerDownloadPurgeTest`, `ServerRepositoryDeleteDownloadsTest`, `DownloaderManagerRequestIdTest`, `DownloadCredentialDestinationTest`, `ServerEditFlowTest` | CI | Partial | Not met | RC-14. A download in a folder the user chose is found by artist, title and album, so another server's matching song can play it (G-15, [OFFLINE_FIRST §10.5](../architecture/OFFLINE_FIRST.md#105-implementation-gaps)). Downloads mixed by an older version's edit stay mixed |
| **011-4** An episode never stands in for a song | Downloads, library lists | `DownloadSavedQueriesTest` | CI | Main cases | No known deviation | Album, genre, year and search only |

## Gaps

| Id | Not protected | Affects |
| --- | --- | --- |
| **RC-01** | Adding a podcast channel answered with a 303, or a 503 without a Subsonic answer, after the server has already acted: it is sent again. No test; a duplicate is possible. New playlists and play reports are covered | 003-1 |
| **RC-02** | Saving on a real device while a request hangs: `E2E022` runs only by hand | 002-2 |
| **RC-03** | A real end of the app's process during a send (`E2E023`), or between the two steps that save a resume position (`E2E024`), is tested only by hand | 002-1, 002-6 |
| **RC-04** | Cast with a real receiver. A receiver that reports only a part of the queue is tested with a simulated one; nothing has run on hardware | 004-1, 010-1, 010-3 |
| **RC-05** | The offline suite has two cases that fail for reasons in the test or its environment. One of them, a download cut in the middle, tests nothing at the moment | All entries that run `Weekly, device` |
| **RC-06** | Pull to refresh is tested against a stand-in server with virtual time only, not on a device or a real server. So is that a refreshed podcast or share list is shown offline | 005-1, 005-2, 006-2 |
| **RC-09** | No test notices a second connectivity listener, or an edited schema file of a released version | 001-3, 001-5 |
| **RC-10** | "Shown at once while a send hangs" is not tested for shares, bookmarks, the play queue, plays and new podcasts | 002-1 |
| **RC-11** | A playlist change has no attempt limit of its own. Only the background job that sends it stops, after three repeats, and waits for the next event. No test covers this. "Exactly one owner" is checked by review | 001-4, 002-5 |
| **RC-12** | Not tested: other failures of an episode download on the server; a now-playing notice that is dropped; whether the HTTP client itself repeats a direct request on a broken connection | 002-8 |
| **RC-13** | A failed automatic refresh after a change of the music folder is tested on Home, Library, Albums, Artists and the song list of a genre, not of a year. A failed periodic library sync is tested only with Albums, Podcasts or Library shown; a failed read by the car only with Albums shown on the phone; a waiting change that is refused or not delivered only for a like, with Albums or Library shown. On the other screens these three have no test of their own: `PullRefreshFeedbackAuditTest` only checks in the sources that the shared piece alone can show a pull's message | 005-3 |
| **RC-14** | Not tested: that an edit which writes over a server entry removes its saved library; the server filter on every screen; downloads in a folder the user chose | 004-3, 011-3 |
| **RC-15** | Migrations run in CI on a desktop database. Android 7 and the newest Android only by hand. An update with waiting changes is tested for one version step only | 001-5 |
| **RC-16** | Refusals, late answers and account changes have no device case | 003-2, 003-4, 004-1 |
| **RC-17** | The queue screen's own wiring to the queue edits has no UI test; the calls it makes are tested | 002-1, 010-3 |
| **RC-19** | The HTTP cache after a real end of the process, on a device or with a real server. The tests close the cache to stand for the end of the process and use a stand-in server. A real end of the process is checked only by hand | 001-1, 004-3 |
| **RC-20** | A list kept only in the HTTP cache: a late older answer, or a failed plain read, can replace a newer stored copy. Offline the older list, or none, is shown. No test protects the rule | 001-2, 003-4, 003-5, 005-2 |

## Run by hand

Test accounts and test servers only, never a personal server or phone. Set-up and safety rules: [`tools/api-compat/README.md`](../../tools/api-compat/README.md).

| Test | Needs | Command, in `tools/api-compat` |
| --- | --- | --- |
| `E2E022`: save while a request hangs | An emulator. The radio case needs the administrator role and a server that lets the app add stations (not LMS) | `./run-e2e.sh navidrome emulator-5560 --fault-proxy --role ADMIN --class com.gesaracino.cithara.e2e.E2E022HeldDeliveryTest` |
| `E2E023`: real end of the process | An emulator that allows `su`, and a running, ready server. **It clears the app's data on the emulator** | `./e2e-process-kill.sh navidrome emulator-5560` |
| `E2E024`: end of the process between the two steps of a resume position | As `E2E023`, with a second test account and `sqlite3` on the emulator. **It clears the app's data on the emulator** | `./e2e-process-kill.sh gonic emulator-5560 --scenario resume` |
| Other `E2E…` cases | An emulator | `./run-e2e.sh` with `--class` |

Device tests that need no server run from the repository root with `./gradlew connectedFullDebugAndroidTest`, limited to the class, with `ANDROID_SERIAL` set to an emulator: `NoticeRoutingPlatformTest`, and the migration tests on Android 7 and the newest version.

**Hardware**

| Session | Needs | Covers |
| --- | --- | --- |
| Cast | A Cast device and two test accounts, ideally with songs that have the same ids | 010-1 to 010-3, RC-04 |
| UPnP | A UPnP renderer and a test account | 010-1 |
| Android Auto | The desktop head unit or a car, and a test account | 009-1, 009-2 |

A Cast session is required before a public release.

## Upkeep

- Update this file when an invariant, a workflow or a coverage status changes, not for every new test.
- The three columns are independent. Change each only on its own evidence.
- A corrected defect gets a permanent test that failed before the correction.
- Remove a gap when a test closes it. Its number is not used again.
