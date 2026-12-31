# Regression coverage

This file links every invariant of the [architecture decision records](../architecture/decisions/README.md) to the tests that protect it, says when those tests run, and lists what is not protected.

- **It is the index of tests for decisions.** A row lists the [behavioural specifications](specifications/README.md) of its invariant, which name the tests of each observable rule, and names a test class itself only where none of them does. `BS-000-…` are in `other-decisions.md`, the others in the file of their decision. ADRs link here and name no tests.
- Its rows name test classes, not methods. Checked against the code on 2026-12-23; the rows on answers, support, lists and the server profile on 2026-12-25; those on the HTTP cache on 2026-12-26; rows 001-2, 003-3, 004-2, 005-2, 007-5 and 008-1 on 2026-12-28; rows 005-2 and 007-5 again on 2026-12-29. The state of rows 001-3, 003-2 and 004-4 was set again on 2026-12-29 from the existing records, without a new run. Rows 003-3, 003-4, 003-6, 005-1, 005-3, 006-2, 008-1 and 011-2 and gaps RC-20 and RC-21 got their text of 2026-12-29 from the existing records and reading of the code; no test was run for it. On 2026-12-29 the tests of the rows were replaced by specification identifiers where these name them, and the limits of row 004-4 and the coverage of row 011-2 were corrected from the existing records, without a run. Row 008-4 was added on 2026-12-29 and rows 003-5, 005-2 and 006-2 got new limits with the texts of that day, from the existing records and reading of the code; no test was run for it. On 2026-12-30 rows 001-3, 004-4, 005-2 and 006-2 and gaps RC-01, RC-06, RC-09, RC-12 and RC-20 were changed with tests that ran locally, not in CI. Later that day the limits of rows 001-1, 001-4, 002-4, 002-7, 003-1 to 003-5, 004-2, 005-1 to 005-3, 006-2, 007-2, 007-5, 009-3 and 011-2 and gaps RC-06, RC-10, RC-11 and RC-14 were brought in line with the tests that exist, and RC-22 was added; no state and no coverage changed. Rows 003-1 and 003-3 became "Not met" the same day, from marked tests that ran locally, not in CI; their coverage did not change. The coverage of rows 002-7, 007-2 and 009-3 became "Main cases" the same day, after a local run of the whole suites and of the five servers, not in CI; whether the rule is met did not change.
- The text on playlist visibility in row 003-5, and the removal of BS-000-405 from the behaviours without an adequate test, are of 2026-12-31.
- **Search it** by invariant (`002-3`), gap (`RC-01`), specification (`BS-002-001`), test class or feature.

## When tests run

| Run | Starts | Runs | Does not run |
| --- | --- | --- | --- |
| **CI** ([`ci.yml`](../../.github/workflows/ci.yml)) | A push to `main` or `development`; a pull request opened, updated or reopened from a branch of this repository | JVM tests of the three flavours, lint, the check of the behavioural specifications, release builds | Real servers, devices |
| **Server integration** ([`server-integration.yml`](../../.github/workflows/server-integration.yml)) | Mondays; by hand | The `servertest` package against five real servers | Screens, devices |
| **Offline suite** ([`offline-suite.yml`](../../.github/workflows/offline-suite.yml)) | Tuesdays; by hand | Device cases tagged `@OfflineSuite`, on one emulator with Navidrome | All other device cases |
| **Local** | By hand | Everything else, see [Run by hand](#run-by-hand) | |

- CI compares the [behavioural specifications](specifications/README.md) with the tests: before the run, their format, states and named tests against the accepted tables; after it, that every named test ran in each of its flavours. It does not run the tests on real servers or devices that a specification names. A known deviation, an observation, a pending revalidation and a named gap are not passes.
- This check is part of CI since 2026-12-29, so a run on GitHub includes it only from the first push after that date.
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

Unless noted, classes are JVM tests and run in CI. The classes in `app/src/testFull`, most of those for the car, Cast and the playback service, run in the Full flavour only, although Play ships the same code. `E2E…` are device cases and `INTEG…` are cases on real servers.

## Coverage by decision

### ADR-001

[The phone's database is what the user sees](../architecture/decisions/ADR-001-offline-first.md)

| Invariant and scenario | Component | Tests | Runs in | Coverage | Met today | Limits |
| --- | --- | --- | --- | --- | --- | --- |
| **001-1** Saved content at once; stays when a refresh fails | Library screens | BS-000-101, BS-000-116, BS-000-118, BS-000-120, BS-000-710, BS-000-722, BS-000-725, BS-000-733, BS-001-001, BS-001-002, BS-001-003, BS-001-004, BS-001-005, BS-001-018; also `PlaylistPageRefreshTest`, `ListRetryTest`, `ListRetryViewModelTest`, `FailedRefreshKeepsStoredListTest`, `PodcastClientCreationTest`, `HttpCacheOverlapTest` | CI; weekly, device | Partial | No known deviation | The JVM tests check the decision, not every screen. RC-19. Lists stored after the cache folder is emptied under a running app can be gone after the next start (`HttpCacheIsolationTest`). BS-001-002 also covers screens outside ADR-001’s scope. After a failed automatic read, the folder index, folder contents or podcast catalogue can stay visible while the HTTP cache loses the copy needed offline (BS-000-103, RC-20). |
| **001-2** A failed or incomplete answer deletes nothing | List synchronizers | BS-000-102, BS-000-103, BS-000-104, BS-000-105, BS-001-006, BS-001-007, BS-001-008, BS-007-009; also `LibraryEmptyIndexOrderTest`, `IncompleteArtistAlbumListTest`, `RadioOutboxListAnswerTest`, `BookmarkListAnswerTest`, `PlaylistUnsaidCountTest`, `PlaylistOutboxUnsaidCountTest`, `PlaylistReadTest` | CI | Partial | Not met | The stored copy of a network-only list, after a failed plain read: RC-20 |
| **001-3** Offline only on evidence, one definition | Connectivity, reachability | BS-000-302, BS-000-735, BS-001-009, BS-001-010, BS-001-011, BS-001-012, BS-001-013 | CI; weekly, device | Main cases | Limited | RC-09. Some parts ask Android directly, and background work needs a validated network (G-05, G-06 in [OFFLINE_FIRST §10.5](../architecture/OFFLINE_FIRST.md#105-implementation-gaps)). A server that answers the reachability check too slowly is shown as offline until its next answer (shown by a marked test); `ServerReachabilityOkHttpTest` holds that result |
| **001-4** No polling; retries have a limit | Reachability, outbox | BS-000-303, BS-001-005, BS-001-014, BS-001-015, BS-002-009; also `E2E021` | CI; weekly, device | Partial | No known deviation | RC-11. "No polling" is tested for the reachability check only (BS-001-014); the rest is checked by review |
| **001-5** An update keeps the data | Database | BS-001-016, BS-001-017; also `AppDatabaseMigration…Test` | CI; local | Partial | No known deviation | RC-09, RC-15 |

### ADR-002

[A change is saved with an outbox entry, then sent](../architecture/decisions/ADR-002-outgoing-changes.md)

| Invariant and scenario | Component | Tests | Runs in | Coverage | Met today | Limits |
| --- | --- | --- | --- | --- | --- | --- |
| **002-1** Saved atomically and shown before any request | Outbox, saved queue | BS-000-301, BS-002-001, BS-002-002, BS-002-003, BS-002-017; also `HeldDeliveryTest`, `ResumeSaveBehindReadTest`; `INTEG029Suite` | CI; weekly, servers; local (device) | Partial | Not met | Resume positions only: see the limitation in [ADR-002](../architecture/decisions/ADR-002-outgoing-changes.md). Their tests cover the recovery at the next start, not an atomic save. RC-10, RC-17. The server is not told which entry of a repeated song is current, and LMS does not keep a saved queue in order |
| **002-2** No request under a lock that a save needs | Outbox, podcasts, radio, playlists | BS-000-305, BS-002-004 | CI; local (device) | Main cases | No known deviation | `HeldDeliveryTest` uses a stand-in for the delivery and checks a plain outbox save, a radio station, a like and a library cache commit. RC-02 |
| **002-3** An answer applies only to the version sent | Outbox | BS-002-005; also `OutboxDeliveryIsolationTest` | CI | Main cases | No known deviation | |
| **002-4** Edited while it is sent: latest intent wins | Outbox | BS-000-305, BS-000-309, BS-002-006, BS-002-007, BS-002-020 | CI; weekly, servers | Partial | No known deviation | A new playlist that is edited while its creation is being sent is not tested (BS-002-007) |
| **002-5** One owner sends and retries, with a limit | Outbox, likes, playlists | BS-000-311, BS-002-008, BS-002-009; also `HeldRetryWakeUpTest` | CI | Partial | No known deviation | RC-11 |
| **002-6** Changes survive restart, process end, lost connection | Outbox | BS-000-301, BS-002-010, BS-002-011, BS-003-004; also `PlayOutboxRestartTest` | CI; weekly, servers and device; local | Simulated | No known deviation | A real end of the process only by hand: RC-03 |
| **002-7** Same item in order | Outbox, playlists | BS-002-012 | CI | Main cases | No known deviation | An earlier change that is refused or unclear holds back later ones to the same item ([ADR-002](../architecture/decisions/ADR-002-outgoing-changes.md)). Its four JVM classes passed locally on 2026-12-30, 73 cases in each of Full, Libre and Play; `INTEG029Suite`, which BS-002-012 names too, ran on the five servers the same day |
| **002-8** A direct operation handles its own failure | Share links, library scan, episode download on the server, now playing | BS-002-013, BS-002-014, BS-002-015, BS-002-016 | CI | Partial | Not met | RC-12 |

### ADR-003

[Unknown outcomes, refusals and late answers](../architecture/decisions/ADR-003-outcomes-and-answers.md)

| Invariant and scenario | Component | Tests | Runs in | Coverage | Met today | Limits |
| --- | --- | --- | --- | --- | --- | --- |
| **003-1** Unknown outcome is never repeated blindly | Outbox: podcasts, radio, playlists, plays | BS-000-108, BS-000-109, BS-000-401, BS-000-410, BS-000-412, BS-002-016, BS-003-001, BS-003-002, BS-003-003, BS-003-004, BS-003-009, BS-003-015, BS-003-017, BS-003-019, BS-003-022; also `PlayOutboxRestartTest` | CI; weekly, servers | Partial | Not met | A new podcast channel answered with a 503 or a 303 is sent again (shown by marked tests: three requests, BS-003-001): RC-01. The HTTP client itself can send a new share link twice: RC-12. A play or a new playlist left waiting by an older version can be sent once more |
| **003-2** A refusal is stored; Retry and Discard | Outbox, notices | BS-000-407, BS-000-415, BS-000-417, BS-000-709, BS-003-005, BS-003-006, BS-003-021 | CI | Main cases | Limited | RC-16. Shown by marked tests: a refused play, new playlist, new podcast, new station or song added to a playlist has no Retry in the list of waiting changes (BS-000-415); a like of an item the server no longer has leaves no entry and the heart stays; a refused new playlist, new station, station edit or added song still shows in its list (BS-003-005) |
| **003-3** Temporary and sign-in failures are not refusals | Answer classification | BS-000-410, BS-000-413, BS-000-414, BS-000-415, BS-000-416, BS-000-503, BS-000-709, BS-000-735, BS-003-007, BS-003-008, BS-003-009, BS-003-021; also `DownloadAnswerTest`; `E2E020` | CI; weekly, device | Main cases | Not met | A playlist track change that waits again can be ended as refused by a refused read, although it may have arrived (shown by a marked test, BS-003-009). A 421 on a shared HTTP/2 connection is only simulated. Share edits, likes and downloads have their own rules. An outbox change answered with a 413 is refused, also with `Retry-After` (shown by a marked test, BS-000-415) |
| **003-4** A late answer undoes nothing newer | Likes, ratings, radio, podcasts, shares, resume positions, playlist page, folders | BS-000-104, BS-000-203, BS-000-209, BS-003-010, BS-003-011, BS-003-012, BS-003-016; also `PodcastRetryAfterPullTest`, `FolderPagesPullTest`, `PullDefectsTest` (music folders) | CI | Main cases | Not met | The stored copy of a list in the HTTP cache: RC-20. RC-16 |
| **003-5** Same state and answer, same result; phone and server converge | Outbox, reconciliation | BS-000-101, BS-000-104, BS-000-110, BS-000-121, BS-000-204, BS-003-013, BS-003-014; also `RemovalNotFoundProofTest`; `QueueSnapshotOutboxTest` (a server that leaves out a position of 0) | CI; weekly, servers | Partial | Not met | The stored copy in the HTTP cache can depend on the order of arrival: RC-20. Otherwise checked by review. The design decision for something changed on another device ([ADR-003](../architecture/decisions/ADR-003-outcomes-and-answers.md#design-decision-something-was-changed-on-another-device)) is not built everywhere: a song added to a changed playlist (shown by marked tests, BS-000-401), the expiry of a share link, the choice for a changed radio station and the comparison before a deletion, which has no test (read in the code, not run). After a refused like of an item the server no longer has, phone and server differ (shown by a marked test, BS-003-014). Before the first exchange of a play queue, the phone's queue can replace the server's. The visibility of a playlist is built since 2026-12-31: BS-000-405, BS-000-713 and BS-000-740 name its tests, over a simulated server; the sign-in repair of the same date is under BS-000-741 |
| **003-6** An older answer never replaces a newer one, shown and saved alike | Playlist page, Radio, podcasts, Home's shares and Flashback; the other lists with their own counters | BS-000-104, BS-000-105, BS-000-201, BS-000-202, BS-000-203, BS-000-204, BS-000-206 | CI | Partial | Not met | The stored copy in the HTTP cache: RC-20. A few rare orders on Radio, the playlist page and the podcast lists show an older list, or none, until the next read. Not tested: album notes, artist info and top songs with an older answer that comes last |

### ADR-004

[Servers and accounts are kept apart](../architecture/decisions/ADR-004-server-and-account-isolation.md)

| Invariant and scenario | Component | Tests | Runs in | Coverage | Met today | Limits |
| --- | --- | --- | --- | --- | --- | --- |
| **004-1** Sent and recorded only for its own account | Outbox, playback, server editor, car lists | BS-000-213, BS-000-734, BS-004-001, BS-004-002, BS-004-018, BS-004-021; also `QueueEditDurabilityTest` (remote control); Cast: see 010-3 | CI | Main cases; Cast: simulated; car: callback level, no real car | Limited | RC-04, RC-16. An edit of the server in use that changes account or library ends the session ([OFFLINE_FIRST §4.2](../architecture/OFFLINE_FIRST.md#42-server-ownership)); its test simulates the Cast receiver and does not run the main screen. A song id that both servers listed in the car means the song of the server in use |
| **004-2** Answers for a removed library change nothing | Outbox, synchronizers | BS-004-003, BS-004-004; also `PurgeGapPassFenceTest`, `OutboxClaimCommitTest` | CI | Main cases | Limited | No answer of a removed library was seen to change anything. Six library passes rely on cancel-and-join, not the epoch fence; one that starts during the deletion can record a new library as read with a part missing (shown by marked tests, BS-004-003; G-22, [OFFLINE_FIRST §10.5](../architecture/OFFLINE_FIRST.md#105-implementation-gaps)) |
| **004-3** Saved data stays with its server and account | Database, server editor, car lists | BS-000-501, BS-000-508, BS-000-734, BS-004-005, BS-004-006, BS-004-007, BS-004-017, BS-004-018, BS-004-020, BS-007-005; also `EditedServerPlaybackTest` | CI | Partial | Not met | RC-14, RC-19. Files in a chosen folder are matched by name, across servers (see 011-3). HTTP cache entries of an edited or deleted server stay ([API client §16](../architecture/API_CLIENT_ARCHITECTURE.md#16-limits-to-know)) |
| **004-4** No secrets in logs, cache keys, evidence | Logging, caches | BS-004-008, BS-004-009, BS-004-010, BS-004-011; also `HttpCacheOwnershipTest` (the one-time clear runs before any client has the cache; that it removes entries with credentials is in `ApiCacheKeyTest`) | CI | Partial | Not met | Verified in part. The remaining work is planned |
| **004-5** Credentials and headers go only to their server | HTTP clients, downloads | BS-004-012, BS-004-013, BS-004-014, BS-004-015, BS-004-016, BS-004-019, BS-004-022, BS-004-023, BS-004-024 | CI | Partial | Not met | Verified in part. The remaining work is planned |

### ADR-005

[A pull asks the server; an automatic refresh stays quiet](../architecture/decisions/ADR-005-refresh.md)

| Invariant and scenario | Component | Tests | Runs in | Coverage | Met today | Limits |
| --- | --- | --- | --- | --- | --- | --- |
| **005-1** One pull, the content requests, once | All refreshable screens | BS-000-119, BS-000-216, BS-000-218, BS-005-001, BS-005-002, BS-005-003, BS-005-004, BS-005-005, BS-005-006, BS-005-007, BS-005-008, BS-005-023; also `PullGestureTest`, `LibraryViewModelPullRefreshTest` | CI | Main cases | Limited | If the network is lost while a pull runs, the message of a second pull comes only when the first has ended (read in the code, not run; no test). Almost only against a stand-in server: RC-06 |
| **005-2** Spinner at most 3 s; content stays; the user learns the result | All refreshable screens | BS-000-104, BS-000-201, BS-000-203, BS-000-204, BS-000-206, BS-000-208, BS-000-209, BS-000-210, BS-000-211, BS-000-212, BS-000-213, BS-000-214, BS-000-215, BS-000-217, BS-000-218, BS-005-005, BS-005-008, BS-005-009, BS-005-010, BS-005-011, BS-005-012, BS-005-013, BS-005-014, BS-005-015, BS-005-016, BS-005-017, BS-005-023 | CI | Main cases | Not met | A late answer can replace a newer stored copy in the HTTP cache: RC-20. Almost only against a stand-in server: RC-06 |
| **005-3** Automatic refresh is quiet | All refreshable screens | BS-005-008, BS-005-018, BS-005-019, BS-005-020, BS-005-021, BS-005-022; also `AutomaticRefreshWaitsTest`, `OfflineNoticeAuditTest` (one of its cases) | CI | Partial | No known deviation | RC-13. One exception is allowed, for an item that the server reliably confirms as gone ([ADR-005](../architecture/decisions/ADR-005-refresh.md#005-3-in-detail)); that an unclear answer never interrupts is not tested |

### ADR-006

[No circuit breaker](../architecture/decisions/ADR-006-no-circuit-breaker.md)

| Invariant and scenario | Component | Tests | Runs in | Coverage | Met today | Limits |
| --- | --- | --- | --- | --- | --- | --- |
| **006-1** No stored state holds requests back | Capabilities, reachability | BS-000-710, BS-006-001, BS-006-002; also `AnswerIsNeverNotSupportedTest` | CI | Partial | No known deviation | The return of a breaker is checked by review |
| **006-2** Limits of the reachability check | Reachability | BS-000-722, BS-001-014, BS-005-003, BS-006-003, BS-006-004, BS-006-005, BS-007-004; also `AutomaticRefreshWaitsTest` (the app's own refreshes wait), `PlayServerCheckTest` | CI | Partial | Limited | "In memory only" and "no failure count": by review. A pull while the server is marked as not reachable has one case on a device: RC-06. A check that only runs out of time marks the server as not reachable (shown by a marked test; see 001-3). Some reads that the app starts by itself do not wait while the server is not reachable (BS-006-008; read in the code, no test). One exception is allowed: an attempt that the outbox already scheduled asks the server once, at most eight checks for one change ([ADR-006](../architecture/decisions/ADR-006-no-circuit-breaker.md)); built so (read in the code), not verified |

### ADR-007

[Subsonic 1.16.1, five servers, support on evidence](../architecture/decisions/ADR-007-servers-and-capabilities.md)

| Invariant and scenario | Component | Tests | Runs in | Coverage | Met today | Limits |
| --- | --- | --- | --- | --- | --- | --- |
| **007-1** Documented operations of 1.16.1 | API client | BS-007-001, BS-007-002, BS-008-002; also the `…RequestTest` classes; `servertest` | CI; weekly, servers | Main cases | No known deviation | Podcast episode download on the phone: see 008-1 |
| **007-2** Extensions only when declared | API client, lyrics, seeking | BS-000-501, BS-007-003 | CI | Main cases | No known deviation | Each of the four extensions in use has a test (BS-007-003). What the servers declare is checked weekly only. The nine JVM classes of BS-000-501 and BS-007-003 passed locally on 2026-12-30, 163 cases in each of Full, Libre and Play; their four server suites ran on the five servers the same day |
| **007-3** "Not supported" only on conclusive evidence | Capabilities | BS-000-502, BS-000-503, BS-000-504, BS-000-505, BS-007-002, BS-007-004, BS-007-005, BS-007-006 | CI | Main cases | No known deviation | No documented server limit is declared today |
| **007-4** Server differences in one place, with evidence | Server rules | BS-000-506, BS-000-507, BS-007-007, BS-007-009, BS-007-010 | CI | Main cases | Limited | One rule has no recorded evidence yet |
| **007-5** Works with the five servers | API client, outbox | BS-000-506, BS-007-008; also `servertest`; with Gonic's recorded empty podcast lists, `ShareAndPodcastListAnswerTest`, `FailedRefreshKeepsStoredListTest`, `RemovalNotFoundProofTest`, `CarCapabilityAndCoverTest`; `SanitizerTest` (a recording keeps a member sent as `null`) | CI; weekly, servers | Main cases | Limited | A problem can stay unseen for a week. The suite sends its requests through a relay on the same computer and asks for songs with a client of its own, not with the player. Known defects of single servers ([upstream issues](../api/upstream-issues/README.md)); LMS refuses a podcast episode download to the phone (008-1), and its decade song list can be incomplete or empty |

### ADR-008

[Documented behaviour only](../architecture/decisions/ADR-008-documented-behaviour.md)

| Invariant and scenario | Component | Tests | Runs in | Coverage | Met today | Limits |
| --- | --- | --- | --- | --- | --- | --- |
| **008-1** Nothing relies on undocumented behaviour | Whole app | BS-008-001, BS-008-002, BS-008-005; also, for Media3, the `Media3…ContractTest` classes | CI, for Media3 | Review | Not met | Known deviations: podcast episode download on the phone (LMS refuses it); some other uses of libraries, their correction is planned |
| **008-2** Known library defects stay visible | Media3 | BS-008-003; also the Media3 contract tests and their report in CI | CI | Main cases | No known deviation | |
| **008-3** A Media3 upgrade ends with the revalidation | Media3 | BS-008-004 | CI | Main cases | No known deviation | It compares versions with a record edited by hand |
| **008-4** A change of the HTTP client's version is noticed; validated or pending, never mixed | HTTP client | BS-008-005; `HttpClientVersionTest`, `HttpClientVersionRulesTest` and the baseline check | CI | Partial | Limited | The check is built; no revalidation has been done: the first record only names the versions in use. The check shows that evidence is named, not that it is true |

### ADR-009

[One event, one message in the car](../architecture/decisions/ADR-009-media-session-and-car-messages.md)

| Invariant and scenario | Component | Tests | Runs in | Coverage | Met today | Limits |
| --- | --- | --- | --- | --- | --- | --- |
| **009-1** One message, code by meaning | Media session, notices | BS-000-728, BS-000-730, BS-000-737, BS-009-001, BS-009-006 | CI | Main cases | No known deviation | |
| **009-2** Documented route; controls stay | Media session, notices | BS-000-731, BS-009-002, BS-009-006; also `Media3FatalErrorDeliveryContractTest` | CI; local (device) | Main cases | No known deviation | A real car: by hand |
| **009-3** Only the needed data in a message | Media session, notices | BS-009-003, BS-009-004 | CI | Main cases | Not verified | The check that a server name is not an address reads only the text. Passed locally on 2026-12-30: four JVM classes, 137 cases in each of Full, Libre and Play, and `CarBrowseMessagesTest` and `CarServerNameBrowseTest`, 6 cases, in Full only |
| **009-4** Audio session id of the player in use | Media session, equalizer | BS-009-005 | CI | Main cases | Limited | Known Media3 defect: after a change of player a controller can report no id. Three cases show it and are reported apart |

### ADR-010

[One owner of playback](../architecture/decisions/ADR-010-playback-ownership.md)

| Invariant and scenario | Component | Tests | Runs in | Coverage | Met today | Limits |
| --- | --- | --- | --- | --- | --- | --- |
| **010-1** Only the player in use saves positions | Media service, Cast | BS-010-001 | CI | Simulated | No known deviation | RC-04 |
| **010-2** One play, one history entry; finished stays finished | Media service, history, bookmarks | BS-000-507, BS-010-002, BS-010-003; also `PlayReportOutboxWireTest`, `QueueEditDurabilityTest` | CI; weekly, servers | Partial | Limited | A play that an older version left waiting can be counted twice on the server after the update. Gonic also counts a "now playing" notice as a play ([known server defect](../api/upstream-issues/gonic-1-now-playing-counts-as-play.md)) |
| **010-3** Nothing recorded for an unverified item; a foreign queue replaces nothing | Cast, queue screen, "Undo", remote control | BS-004-002, BS-010-004, BS-010-005, BS-010-009, BS-010-010; also `CastPartialQueueHandBackTest`, `QueueEditDurabilityTest`, `SavedQueueOfferTest` | CI | Simulated | Limited | RC-04, RC-17. Not tested: a real receiver; a restart of the app (the bar with "Undo" is only in memory); the main screen, which these tests do not run (for late work they call its methods, some with a stand-in for the screen). "Undo" can still save another account's ids in the case named in [ADR-010](../architecture/decisions/ADR-010-playback-ownership.md) |
| **010-4** Offline, a missing song stops playback | Media service | BS-010-006 | CI; weekly, device | Partial | No known deviation | No JVM test that the service keeps the queue. The device case does not check the position |
| **010-5** Recovery is limited; nothing starts by itself | Media service | BS-010-007, BS-010-008 | CI; weekly, device | Main cases | No known deviation | |

### ADR-011

[Downloads work without internet and belong to their server](../architecture/decisions/ADR-011-downloads.md)

| Invariant and scenario | Component | Tests | Runs in | Coverage | Met today | Limits |
| --- | --- | --- | --- | --- | --- | --- |
| **011-1** Not blocked only because internet is missing | Downloads | BS-011-001, BS-011-002 | CI | Main cases | No known deviation | |
| **011-2** Kept after connection and sign-in failures; no error answer stored | Downloads, cover cache | BS-011-003, BS-011-004, BS-011-005, BS-011-006, BS-011-007, BS-011-008, BS-011-009; also `MediaHttpPathTest` (ranges, resume, time-outs of the connection) | CI; weekly, device | Partial | Not met | An HTTP 400, 404 or 410 without a Subsonic error is not handled as [ADR-011](../architecture/decisions/ADR-011-downloads.md) says (shown by marked tests, BS-011-006). RC-05. Not checked for every error code a server can put into a stream |
| **011-3** Belongs to its server and account | Downloads, server editor | BS-000-607, BS-000-608, BS-004-017, BS-004-018, BS-004-022, BS-011-010, BS-011-011 | CI | Partial | Not met | RC-14. A download in a folder the user chose is found by artist, title and album, so another server's matching song can play it (G-15, [OFFLINE_FIRST §10.5](../architecture/OFFLINE_FIRST.md#105-implementation-gaps)). Downloads mixed by an older version's edit stay mixed |
| **011-4** An episode never stands in for a song | Downloads, library lists | BS-000-607, BS-011-013 | CI | Main cases | No known deviation | Album, genre, year and search only |

## Gaps

| Id | Not protected | Affects |
| --- | --- | --- |
| **RC-01** | Adding a podcast channel answered with a 303, or a 503 without a Subsonic answer, after the server has already acted: it is sent again, and a duplicate is possible. Marked tests assert the rule and fail as known deviations (`PodcastChannelAddAnswerTest`). New playlists and play reports are covered | 003-1 |
| **RC-02** | Saving on a real device while a request hangs: `E2E022` runs only by hand | 002-2 |
| **RC-03** | A real end of the app's process during a send (`E2E023`), or between the two steps that save a resume position (`E2E024`), is tested only by hand | 002-1, 002-6 |
| **RC-04** | Cast with a real receiver. A receiver that reports only a part of the queue is tested with a simulated one; nothing has run on hardware | 004-1, 010-1, 010-3 |
| **RC-05** | The offline suite has two cases that fail for reasons in the test or its environment. One of them, a download cut in the middle, tests nothing at the moment | All entries that run `Weekly, device` |
| **RC-06** | Pull to refresh is tested against a stand-in server. On a device with a real server only two cases exist (`E2E020OfflineScreensTest`): a pull on Home while the server refuses connections, and one on Library once it is back. Tested against a stand-in server only: that a refreshed podcast or share list is shown offline | 005-1, 005-2, 006-2 |
| **RC-09** | No test notices a second connectivity listener inside `ConnectivityMonitor.kt`, or an edited schema file of a released version | 001-3, 001-5 |
| **RC-10** | While a send hangs: that the screen shows the change at once is not tested for shares, resume positions, the play queue and podcasts. That the change is saved meanwhile is tested for these, but not for a play | 002-1 |
| **RC-11** | A playlist change has no attempt limit of its own. Only the background job that sends it stops, after three repeats, and waits for the next event. The limit of the job is tested (`OutboxWorkerCapTest`); a playlist change followed to the end of its attempts is not. "Exactly one owner" is checked by review | 001-4, 002-5 |
| **RC-12** | The HTTP client itself can send a direct request twice. Marked tests assert that it is sent once and fail as known deviations (`DirectRequestRepeatTest`) | 002-8 |
| **RC-13** | A failed automatic refresh after a change of the music folder is tested on Home, Library, Albums, Artists and the song list of a genre, not of a year. A failed periodic library sync is tested only with Albums, Podcasts or Library shown; a failed read by the car only with Albums shown on the phone; a waiting change that is refused or not delivered only for a like, with Albums or Library shown. On the other screens these three have no test of their own: `PullRefreshFeedbackAuditTest` only checks in the sources that the shared piece alone can show a pull's message | 005-3 |
| **RC-14** | Not tested: that an edit which writes over a server entry empties every table of its saved library (tested with real reads of album and artist lists and pages, resume positions and genres); the server filter on every screen; downloads in a folder the user chose | 004-3, 011-3 |
| **RC-15** | Migrations run in CI on a desktop database. Android 7 and the newest Android only by hand. An update with waiting changes is tested for one version step only | 001-5 |
| **RC-16** | Refusals, late answers and account changes have no device case | 003-2, 003-4, 004-1 |
| **RC-17** | The queue screen's own wiring to the queue edits has no UI test; the calls it makes are tested | 002-1, 010-3 |
| **RC-19** | The HTTP cache after a real end of the process, on a device or with a real server. The tests close the cache to stand for the end of the process and use a stand-in server. A real end of the process is checked only by hand | 001-1, 004-3 |
| **RC-20** | A list kept only in the HTTP cache: a late older answer, or a failed plain read, can replace a newer stored copy. Offline the older list, or none, is shown. Tests assert the rule and fail as known deviations (`LateStoredAnswerTest`, `FailedOpeningKeepsStoredListTest`) | 001-2, 003-4, 003-5, 003-6, 005-2 |
| **RC-21** | Background delivery of a like starts no download: no invariant row and no test. Today a like confirmed in the background starts its download (read in the code, not run) | ADR-002, background delivery |
| **RC-22** | Approved behaviours without a test, or with a test for a part only: listed by invariant [below](#behaviours-without-an-adequate-test) | See the list |

### Behaviours without an adequate test

The coverage of these [specifications](specifications/README.md) is not adequate: each says what is missing under **Scenarios** (`Gap:`), and names the gap above where that is the reason. It is no statement about the app, whose state each specification gives apart. For 004-4 and 004-5 see their rows.

| Invariant | No test | A part only | Checked by review |
| --- | --- | --- | --- |
| 001-1 | — | BS-001-001, BS-001-004 | — |
| 001-3 | BS-001-013 | BS-000-302, BS-000-735 | — |
| 001-4 | — | BS-001-014, BS-001-015, BS-002-009 | — |
| 001-5 | — | BS-001-016 | — |
| 002-1 | BS-002-002 | BS-002-001, BS-002-003 | — |
| 002-4 | — | BS-002-007 | — |
| 002-5 | — | BS-002-009 | BS-000-311, BS-002-008 |
| 002-6 | — | BS-002-010, BS-003-004 | — |
| 002-8 | BS-002-014 | — | — |
| 003-1 | — | BS-000-401, BS-003-004 | — |
| 003-2 | — | BS-000-417, BS-003-006 | — |
| 003-3 | — | BS-000-735 | — |
| 003-4 | — | BS-000-203 | — |
| 003-5 | BS-000-121 | BS-000-204, BS-003-013 | — |
| 003-6 | — | BS-000-201, BS-000-202, BS-000-203, BS-000-204, BS-000-206 | — |
| 004-1 | — | BS-004-002 | — |
| 004-3 | — | BS-004-006, BS-004-020 | BS-000-508 |
| 005-1 | BS-000-216 | BS-005-006 | BS-005-023 |
| 005-2 | BS-000-215, BS-000-217 | BS-000-201, BS-000-203, BS-000-204, BS-000-206, BS-005-009 | BS-005-023 |
| 005-3 | — | BS-005-019, BS-005-020, BS-005-021, BS-005-022 | — |
| 006-2 | — | BS-001-014 | BS-006-003, BS-006-005 |
| 007-4 | — | BS-000-507, BS-007-007 | — |
| 007-5 | — | BS-007-008 | — |
| 008-1 | — | — | BS-008-001 |
| 008-3 | — | BS-008-004 | — |
| 009-2 | — | BS-000-731, BS-009-002 | — |
| 010-1 | — | BS-010-001 | — |
| 010-2 | — | BS-000-507, BS-010-002 | — |
| 010-3 | — | BS-004-002, BS-010-004, BS-010-005, BS-010-009, BS-010-010 | — |
| 010-4 | — | BS-010-006 | — |
| 011-1 | — | BS-011-002 | — |
| 011-3 | BS-011-011 | BS-000-608 | — |
| Decisions that no invariant holds | BS-000-207, BS-000-304, BS-000-306, BS-000-406, BS-000-409 | BS-000-402, BS-000-408, BS-000-411, BS-000-602, BS-000-605, BS-000-606, BS-000-610, BS-000-716, BS-006-008 | — |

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

- Update this file when an invariant, a workflow or a coverage status changes, or an invariant gets a new specification, not for every new test: a new test of an observable rule is named in its specification.
- The three columns are independent. Change each only on its own evidence.
- A corrected defect gets a permanent test that failed before the correction.
- Remove a gap when a test closes it. Its number is not used again.
