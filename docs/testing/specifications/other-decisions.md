# Specifications of decisions that no ADR holds

Behaviour that the maintainer decided outside the architecture decision records, or that goes further than an invariant. [How to read a specification](README.md).

### BS-000-101: What a refresh showed is what offline shows

| | |
| --- | --- |
| **Rule** | [001-1](../../architecture/decisions/ADR-001-offline-first.md), [003-5](../../architecture/decisions/ADR-003-outcomes-and-answers.md). Decided by the maintainer on 2026-12-29 |
| **State** | Compliant |
| **Coverage** | Adequate |
| **Open work** | test required first |
| **Scenarios** | `RefreshedListsOfflineTest`, `HttpCachePersistenceTest`, `StoredListsFixtureTest` |

**Given**
- list A is stored.

**When**
- a pull, a Retry or the read after a change brings list B;
- later the app has no network, in the same run or after a restart.

**Then**
- list B is shown, and no request is sent.

**Limits:** exceptions: BS-000-104 (order of answers), BS-000-116 (folder emptied). A real end of the app process is checked by hand, not in CI (RC-19): pulled podcast channels with Gonic and pulled shares with Ampache, on API 37; a music folder was opened again there, not pulled. A new version of the HTTP client is checked this way again, on API 24 and API 37.

### BS-000-102: A failed refresh leaves the stored list

| | |
| --- | --- |
| **Rule** | [001-2](../../architecture/decisions/ADR-001-offline-first.md). Decided by the maintainer on 2026-12-29 |
| **State** | Compliant |
| **Coverage** | Adequate |
| **Open work** | none |
| **Scenarios** | `FailedRefreshKeepsStoredListTest` |

**Given**
- list A is stored.

**When**
- a refresh ends with an error (also inside an "ok" status), without the container of the list (no usable answer), cut off, unreadable, or at another page after a redirect.

**Then**
- list A stays and is what offline shows;
- the screen gets the failure as it was.

**Failure and recovery:** a good answer, also an empty list or one behind a redirect, replaces list A.

**Limits:** Rests on observed behaviour of the HTTP client; the approval covers this implementation only. A container without its list is an empty list. `null` is undefined in the protocol and stays a rule for each server: Gonic's empty podcast lists sent as `null` count as empty, the same answer from another server does not (BS-007-009); a folder list sent as `null` is not decided yet. Which redirects are followed at all: BS-004-013.

### BS-000-103: A failed opening leaves the stored list

| | |
| --- | --- |
| **Rule** | [001-2](../../architecture/decisions/ADR-001-offline-first.md). Decided by the maintainer on 2026-12-29 |
| **State** | Non-compliant |
| **Coverage** | Adequate |
| **Open work** | correction planned; test required first |
| **Scenarios** | `FailedOpeningKeepsStoredListTest`, `FailedOpeningKeepsSavedListsTest` |

**Given**
- list A is stored.

**When**
- the user opens the screen, or the network returns;
- the server answers with an error inside an "ok" status, a 404 or 501, or without the container of the list (no usable answer).

**Then**
- list A stays and is what offline shows.

**Limits:** A container without its list is an empty list; a list sent as `null`: as BS-000-102.

### BS-000-104: An older answer never replaces a newer stored list

| | |
| --- | --- |
| **Rule** | [003-6](../../architecture/decisions/ADR-003-outcomes-and-answers.md), [001-2](../../architecture/decisions/ADR-001-offline-first.md), [003-4](../../architecture/decisions/ADR-003-outcomes-and-answers.md), [003-5](../../architecture/decisions/ADR-003-outcomes-and-answers.md), [005-2](../../architecture/decisions/ADR-005-refresh.md). Decided by the maintainer on 2026-12-27 |
| **State** | Non-compliant |
| **Coverage** | Adequate |
| **Open work** | correction planned; test required first |
| **Scenarios** | `LateStoredAnswerTest#anOlderPlainAnswerDoesNotReplaceARefresh`, `LateStoredAnswerTest#anOlderRefreshDoesNotReplaceAPlainRead`, `LateStoredAnswerTest#anOlderRefreshDoesNotReplaceANewerRefresh`, `LateStoredAnswerTest#anOlderPlainAnswerDoesNotReplaceANewerPlainOne`, `LateStoredAnswerTest#anOlderFailureDoesNotReplaceANewerList`, `LateStoredAnswerTest#ofThreeReadsTheNewestIsKept`, `LateStoredAnswerTest#aNewerAnswerIsKeptWhileAnOlderOneIsStillRead`, `LateStoredAnswerTest#aNewerReadThatStartsWhileAnOlderAnswerIsReadIsKept`, `LateStoredAnswerTest#aCopyThatANewerReadConfirmedIsNotReplacedByAnOlderAnswer`, `LateStoredAnswerTest#aLate304DoesNotBringTheEarlierCopyBack`, `LateStoredAnswerTest#anotherAccountsNewerAnswerDoesNotKeepThisOnesAway`, `LateStoredAnswerTest#anotherServersNewerAnswerDoesNotKeepThisOnesAway`, `LateStoredAnswerTest#readsThatDoNotOverlapAreEachKept` |

**Given**
- two reads of one list overlap, for example the opening and a pull.

**When**
- the answer of the read that was asked first arrives last, or is still being received when the newer one comes.

**Then**
- the newer list is stored and is what offline shows, also after a restart;
- an item the user removed does not come back.

**Limits:** "Newer" means asked later, among the reads that brought a usable list. That the read asked later wins is Cithara's own rule, because Subsonic has no list version.

### BS-000-105: A newer read that brings nothing keeps the older list

| | |
| --- | --- |
| **Rule** | [003-6](../../architecture/decisions/ADR-003-outcomes-and-answers.md), [001-2](../../architecture/decisions/ADR-001-offline-first.md). Decided by the maintainer on 2026-12-29 |
| **State** | Partially compliant |
| **Coverage** | Adequate |
| **Open work** | correction planned; test required first |
| **Scenarios** | `LateStoredAnswerTest#theOlderAnswerIsKeptWhenTheNewerReadBringsNoList`, `LateStoredAnswerTest#anOlderAnswerThatCameWhileTheNewerWasReadIsKeptWhenThatOneIsCutOff` |

**Given**
- two reads of one list overlap.

**When**
- the newer one fails, comes without the container of the list (no usable answer), is cut off or may not be stored;
- the older one brings a good list.

**Then**
- the older good list is stored.

**Limits:** a correction of BS-000-104 must not break this. A container without its list is an empty list, so such a newer read did bring one (BS-000-104); a list sent as `null`: as BS-000-102.

### BS-000-106: A server that forbids storing is obeyed

| | |
| --- | --- |
| **Rule** | Decided by the maintainer on 2026-12-29 |
| **State** | Compliant |
| **Coverage** | Adequate |
| **Open work** | test required first |
| **Scenarios** | `RefreshedListsOfflineTest#nothingIsKeptOfAServerThatAnswersNoStore`, `FailedRefreshKeepsStoredListTest`, `LateStoredAnswerTest#aServerThatForbidsStoringIsObeyedInEveryOrder` |

**Given**
- the server marks its answer "do not store".

**When**
- the list is read, and later opened without a network.

**Then**
- nothing of that answer is kept;
- when no copy exists that was stored earlier, while storing was allowed, and only then, the screen says that nothing is saved;
- a copy stored earlier is not changed by it.

**Limits:** on Nextcloud Music these screens are never available offline. What is shown when an earlier copy exists: BS-001-018.

### BS-000-107: Other restrictions of a server

| | |
| --- | --- |
| **Rule** | Decided by the maintainer on 2026-12-29 |
| **State** | Compliant |
| **Coverage** | Adequate |
| **Open work** | test required first |
| **Scenarios** | `StoredListHeadersTest#aListWithNoCacheIsNeverShownOffline`, `StoredListHeadersTest#aListThatMustBeRevalidatedAndDeclaresNoValidityIsNotShownOffline`, `StoredListHeadersTest#aListThatMustBeRevalidatedIsNotShownOfflineOnceItsValidityHasEnded`, `StoredListHeadersTest#aListThatMustBeRevalidatedIsShownOfflineWhileItsValidityLasts`, `StoredListHeadersTest#aListWhoseValidityHasEndedIsStillShownOffline`, `RestrictedListNothingSavedTest` |

**Given**
- the server says "ask me before you use a copy" (`no-cache`), or "ask me once its validity has ended" (`must-revalidate`).

**When**
- the list is opened without a network.

**Then**
- with `no-cache` the list is never shown without asking the server, so not offline;
- with `must-revalidate` the list is not shown offline once its declared validity has ended, and not at all when none was declared;
- where the list is not shown, the screen says that nothing is saved.

**Limits:** no supported server sends this on a good answer of these lists. While a declared validity lasts, `must-revalidate` does not forbid the copy (RFC 9111, §5.2.2.2); see BS-000-119.

### BS-000-108: Live actions are never answered from the cache

| | |
| --- | --- |
| **Rule** | [003-1](../../architecture/decisions/ADR-003-outcomes-and-answers.md). Decided by the maintainer on 2026-12-29 |
| **State** | Compliant |
| **Coverage** | Adequate |
| **Open work** | none |
| **Scenarios** | `NoStoreOfflineTest`, `ApiCacheKeyTest#ordinarySharesReadStillUsesTheOfflineCache`, `ApiCacheKeyTest#shareWritesAndReadsAlwaysReachTheServer`, `ApiCacheKeyTest#condition1_twoOnlineCallsCarryDifferentSaltsAndTokens`, `ApiCacheKeyTest#condition2_offlineTheSameCallIsServedFromTheCacheOfOneInstance`, `ApiCacheKeyTest#condition3_offlineAnotherUserOrAnotherParameterIsNotServed`, `ApiCacheKeyTest#condition4_afterOnlineCallsTheCacheHoldsNoCredential`, `ApiCacheKeyTest#condition5_legacyModeSendsPAndTheCacheHoldsNoP`, `ApiCacheKeyTest#condition6_pingKeepsTheStoredPairAndTheSignInReadBackWorks`, `ApiCacheKeyTest#condition7_theMediaUrlsOfMusicUtilAndCoverArtGiveTheSamePairTwice`, `ApiCacheKeyTest#d1_afterARestartANewInstanceIsServedFromTheCacheOffline`, `ApiCacheKeyTest#d1_aServerBuiltFromTheServerListAfterARestartIsServedFromTheCacheOffline`, `ApiCacheKeyTest#d2_afterANewSignInTheEntryIsStillServedOffline`, `ApiCacheKeyTest#d3_aFormPostKeepsTheStoredPairInItsBodyAndIsNeverCached`, `ApiCacheKeyTest#d4_streamDownloadAndCoverArtKeepTheStoredPairAndTheFullUrlAsKey`, `ApiCacheKeyTest#d4_aPingOfAnotherCredentialIsNeverAnsweredFromTheEntryOfThisOne`, `ApiCacheKeyTest#d5_theFirstClientEvictsTheOldEntriesOnceAndNothingElse`, `ApiCacheKeyTest#d5_manyClientsOfOneProcessEvictOnlyOnce`, `ApiCacheKeyTest#scr17_serverAwayDeviceConnected_aNetworkOnlyReadIsAnsweredFromTheCache`, `ApiCacheKeyTest#scr17_aCachedFolderListWithTheNetworkPresentAndReachabilityUnreachableIsServedAsSavedData`, `ApiCacheKeyTest#scr17_serverAwayAReadWithNothingSavedIsTheSyntheticFailureAndNeverReachesTheServer`, `ApiCacheKeyTest#scr17_serverAwayProbesWritesPullsAndOtherReadsStillGoToTheNetwork`, `ApiCacheKeyTest#scr17_serverAwayArtistInfoAndTopSongsHaveRoomCopiesSoTheyGoToTheNetwork`, `ApiCacheKeyTest#scr17_appOnlineNothingChanges`, `ApiCacheKeyTest#scr17_deviceOfflineStillAnswersEveryReadFromTheCacheAsBefore`, `OutboxWriteClientTest` |

**Given**
- an earlier answer to the same request exists.

**When**
- the app needs the server's answer now, with or without a network.

**Then**
- only the server's answer counts;
- without one the action fails, and is never reported as done.

**Limits:** The "now playing" notice may be answered from the cache; judged harmless. See also BS-002-013.

### BS-000-109: Checks for a waiting change use and leave no copy

| | |
| --- | --- |
| **Rule** | [003-1](../../architecture/decisions/ADR-003-outcomes-and-answers.md). Decided by the maintainer on 2026-12-26 |
| **State** | Compliant |
| **Coverage** | Adequate |
| **Open work** | none |
| **Scenarios** | `RefreshedListsOfflineTest#theReadsThatCheckAQueuedChangeAreNotStored` |

**Given**
- a change waits, and its result is unclear.

**When**
- the app reads the server to find out.

**Then**
- only a live answer is proof;
- that answer does not change what the screens show offline.

### BS-000-110: A stored answer is not the server's word

| | |
| --- | --- |
| **Rule** | [003-5](../../architecture/decisions/ADR-003-outcomes-and-answers.md). Decided by the maintainer on 2026-12-29 |
| **State** | Compliant |
| **Coverage** | Adequate |
| **Open work** | none |
| **Scenarios** | `PullAsksTheServerTest`, `ServerProfileRefresherTest`, `PodcastCachedEmptyTest`, `ApiCacheKeyTest#ordinarySharesReadStillUsesTheOfflineCache`, `ApiCacheKeyTest#shareWritesAndReadsAlwaysReachTheServer`, `ApiCacheKeyTest#condition1_twoOnlineCallsCarryDifferentSaltsAndTokens`, `ApiCacheKeyTest#condition2_offlineTheSameCallIsServedFromTheCacheOfOneInstance`, `ApiCacheKeyTest#condition3_offlineAnotherUserOrAnotherParameterIsNotServed`, `ApiCacheKeyTest#condition4_afterOnlineCallsTheCacheHoldsNoCredential`, `ApiCacheKeyTest#condition5_legacyModeSendsPAndTheCacheHoldsNoP`, `ApiCacheKeyTest#condition6_pingKeepsTheStoredPairAndTheSignInReadBackWorks`, `ApiCacheKeyTest#condition7_theMediaUrlsOfMusicUtilAndCoverArtGiveTheSamePairTwice`, `ApiCacheKeyTest#d1_afterARestartANewInstanceIsServedFromTheCacheOffline`, `ApiCacheKeyTest#d1_aServerBuiltFromTheServerListAfterARestartIsServedFromTheCacheOffline`, `ApiCacheKeyTest#d2_afterANewSignInTheEntryIsStillServedOffline`, `ApiCacheKeyTest#d3_aFormPostKeepsTheStoredPairInItsBodyAndIsNeverCached`, `ApiCacheKeyTest#d4_streamDownloadAndCoverArtKeepTheStoredPairAndTheFullUrlAsKey`, `ApiCacheKeyTest#d4_aPingOfAnotherCredentialIsNeverAnsweredFromTheEntryOfThisOne`, `ApiCacheKeyTest#d5_theFirstClientEvictsTheOldEntriesOnceAndNothingElse`, `ApiCacheKeyTest#d5_manyClientsOfOneProcessEvictOnlyOnce`, `ApiCacheKeyTest#scr17_serverAwayDeviceConnected_aNetworkOnlyReadIsAnsweredFromTheCache`, `ApiCacheKeyTest#scr17_aCachedFolderListWithTheNetworkPresentAndReachabilityUnreachableIsServedAsSavedData`, `ApiCacheKeyTest#scr17_serverAwayAReadWithNothingSavedIsTheSyntheticFailureAndNeverReachesTheServer`, `ApiCacheKeyTest#scr17_serverAwayProbesWritesPullsAndOtherReadsStillGoToTheNetwork`, `ApiCacheKeyTest#scr17_serverAwayArtistInfoAndTopSongsHaveRoomCopiesSoTheyGoToTheNetwork`, `ApiCacheKeyTest#scr17_appOnlineNothingChanges`, `ApiCacheKeyTest#scr17_deviceOfflineStillAnswersEveryReadFromTheCacheAsBefore` |

**Given**
- the HTTP cache answers a request.

**When**
- the app decides what that answer proves.

**Then**
- it does not make a pull successful, fill the database, prove that a list is empty, show support of a feature, or show that the server is there.

**Limits:** See also BS-005-002, BS-007-005.

### BS-000-111: Lists stored at the same moment are not lost or damaged

| | |
| --- | --- |
| **Rule** | Decided by the maintainer on 2026-12-26 |
| **State** | Compliant |
| **Coverage** | Adequate |
| **Open work** | none |
| **Scenarios** | `HttpCacheOwnershipTest`, `HttpCacheOverlapTest`, `HttpCacheIsolationTest#eachOfTwoServersReadsItsOwnLists`, `HttpCacheIsolationTest#eachOfTwoAccountsOfOneServerReadsItsOwnListsAndAThirdReadsNone`, `HttpCacheIsolationTest#aSwitchOfServerShowsTheListsOfTheServerSwitchedTo`, `HttpCacheIsolationTest#afterSigningOutOnlyTheSameAccountReadsItsLists`, `HttpCacheIsolationTest#anEditedOrDeletedServerShowsNobodyElseItsStoredLists`, `HttpCacheIsolationTest#anAnswerThatArrivesAfterASwitchOfServerIsNotShownForTheOtherServer`, `HttpCacheIsolationTest#anAnswerThatArrivesAfterAChangeOfAccountIsNotShownToTheOtherAccount`, `HttpCacheIsolationTest#aHundredClientsCreatedAndDroppedLeaveOneCache`, `HttpCacheIsolationTest#afterEveryEntryIsEvictedTheSameClientsStoreAgain`, `HttpCacheIsolationTest#aClosedCacheIsOpenedAnewWithWhatWasStored`, `HttpCacheIsolationTest#whatOtherCachesKeepInTheSameFolderSurvivesEvictionClosingAndReopening`, `HttpCacheIsolationTest#emptyingTheFolderWhileTheCacheIsOpenFailsNoRequest`, `HttpCacheIsolationTest#whatIsStoredAfterTheFolderWasEmptiedIsNotFoundByTheNextProcess`, `PodcastClientCreationTest` |

**Given**
- several parts of the app talk to the server at once.

**When**
- one stores a list.

**Then**
- every other part can read it at once;
- no list is lost or damaged by the overlap.

### BS-000-115: A damaged cache takes nothing else with it

| | |
| --- | --- |
| **Rule** | Decided by the maintainer on 2026-12-29 |
| **State** | Non-compliant |
| **Coverage** | Adequate |
| **Open work** | correction planned; test required first |
| **Scenarios** | `HttpCacheIsolationTest#whatOtherCachesKeepInTheSameFolderSurvivesEvictionClosingAndReopening`, `HttpCacheFolderTest#aDamagedIndexCostsNothingButStoredLists`, `HttpCacheFolderTest#theHttpCacheHasAFolderThatItSharesWithNothing`, `HttpCacheFolderTest#afterADamagedIndexListsAreStoredAgainAndCachedMusicStays`, `HttpCacheFolderTest#theOneTimeEvictionTakesNothingButStoredAnswers` |

**Given**
- the index file of the HTTP cache is damaged.

**When**
- the app starts.

**Then**
- only the lists stored in the HTTP cache may be lost; covers, cached music and exports stay;
- the HTTP cache has a folder of its own, which it shares with no other cache.

**Limits:** Downloads are not in this folder. The client's documentation asks that the cache "must have exclusive access to the directory". What becomes of the lists stored so far when the folder changes is not decided yet.

### BS-000-116: The cache folder is emptied while the app runs

| | |
| --- | --- |
| **Rule** | [001-1](../../architecture/decisions/ADR-001-offline-first.md). Decided by the maintainer on 2026-12-29 |
| **State** | Compliant |
| **Coverage** | Adequate |
| **Open work** | test required first |
| **Scenarios** | `HttpCacheIsolationTest#emptyingTheFolderWhileTheCacheIsOpenFailsNoRequest`, `HttpCacheIsolationTest#whatIsStoredAfterTheFolderWasEmptiedIsNotFoundByTheNextProcess`, `HttpCacheFolderTest#afterTheFolderIsEmptiedTheAppGoesOnAndTheNextVisitIsStoredAgain`, `HttpCacheFolderTest#anAnswerUnderWayWhileTheFolderIsEmptiedArrivesComplete` |

**Given**
- the system or the user empties the app's cache.

**When**
- the app goes on running, reads lists, and is later started without a network.

**Then**
- no request fails and the app does not end;
- the lists stored after the folder was emptied may be missing at that start, until the next online visit.

**Limits:** Accepted as a limit; it is looked at again with a new version of the HTTP client.

### BS-000-118: How long and how much is kept

| | |
| --- | --- |
| **Rule** | [001-1](../../architecture/decisions/ADR-001-offline-first.md). Decided by the maintainer on 2026-12-29 |
| **State** | Compliant |
| **Coverage** | Adequate |
| **Open work** | test required first |
| **Scenarios** | `HttpCacheOwnershipTest`, `StoredListAgeTest` |

**Given**
- lists were stored.

**When**
- time passes, or many other answers are stored.

**Then**
- a list is shown offline for at least some weeks, unless Android or a full store removed it earlier;
- when the store is full, the lists not used for longest go first.

**Limits:** The age and size limits (30 days and 10 MB) are values that may change.

### BS-000-119: Automatic reads may use a copy the server calls fresh

| | |
| --- | --- |
| **Rule** | [005-1](../../architecture/decisions/ADR-005-refresh.md). Decided by the maintainer on 2026-12-29 |
| **State** | Compliant |
| **Coverage** | Adequate |
| **Open work** | test required first |
| **Scenarios** | `PullAsksTheServerTest`, `StoredListHeadersTest#whileTheValidityLastsAnOpeningUsesTheCopyAndAPullAsks`, `StoredListHeadersTest#afterTheValidityTheServerIsAskedAndNotChangedShowsTheCopyWhichStaysReadable`, `StoredListHeadersTest#aListWithAVersionMarkAndNoValidityIsAskedForAtEveryOpening` |

**Given**
- the server declared a copy valid for some time, or gave it a version mark.

**When**
- the app opens the list by itself.

**Then**
- while valid: the copy may be shown without a request;
- after that: the server is asked, and "not changed" shows the copy;
- a pull always asks.

**Limits:** no supported server declares one of these lists valid.

### BS-000-120: A stored empty list, offline

| | |
| --- | --- |
| **Rule** | [001-1](../../architecture/decisions/ADR-001-offline-first.md). Decided by the maintainer on 2026-12-29 |
| **State** | Compliant |
| **Coverage** | Adequate |
| **Open work** | none |
| **Scenarios** | `PodcastCachedEmptyTest`, `ShareAndPodcastListAnswerTest`, `E2E020OfflineScreensTest` |

**Given**
- the server's last podcast or share list was empty.

**When**
- the user opens it offline.

**Then**
- the screen says that nothing is saved, and never "No podcasts yet".

**Limits:** differs from lists in the database, which say "No content" (BS-001-004). See also BS-007-009.

### BS-000-121: An item removed while its list was not open

| | |
| --- | --- |
| **Rule** | [003-5](../../architecture/decisions/ADR-003-outcomes-and-answers.md). Decided by the maintainer on 2026-12-29 |
| **State** | Non-compliant |
| **Coverage** | Missing |
| **Open work** | correction planned |
| **Scenarios** | `Gap: no test holds that a removed episode stays hidden offline` |

**Given**
- a podcast episode is in the stored list.

**When**
- its removal is confirmed by the server while no podcast screen is open;
- the app is started without a network.

**Then**
- the episode is not shown.

### BS-000-201: An older answer never replaces a newer one on the screen

| | |
| --- | --- |
| **Rule** | [003-6](../../architecture/decisions/ADR-003-outcomes-and-answers.md), [005-2](../../architecture/decisions/ADR-005-refresh.md). Decided by the maintainer on 2026-12-28 |
| **State** | Partially compliant |
| **Coverage** | Incomplete |
| **Open work** | correction planned |
| **Scenarios** | `AnswerOrderTest`, `LatestSectionLoadTest`, `RadioViewModelTest`, `PlaylistPageRefreshTest`, `PodcastRetryAfterPullTest`, `Gap: some rare orders of answers are not tested (RC-20)` |

**Given**
- two reads of the same list are out at once.

**When**
- the answer of the later read is used first, and the older answer comes after it.

**Then**
- the screen keeps the newer list;
- a failure of the older read says nothing about the list.

**Limits:** That the read asked later wins is Cithara's own rule, because Subsonic has no list version.

### BS-000-202: A newer read that is out or failed does not count

| | |
| --- | --- |
| **Rule** | [003-6](../../architecture/decisions/ADR-003-outcomes-and-answers.md). Decided by the maintainer on 2026-12-28 |
| **State** | Partially compliant |
| **Coverage** | Incomplete |
| **Open work** | correction planned |
| **Scenarios** | `AnswerOrderTest`, `RadioStaleListReadTest`, `PlaylistRepositoryServerScopeTest`, `PodcastRetryAfterPullTest`, `PullAllScreensTest`, `Gap: the known rare cases have no test of the approved behaviour (RC-20)` |

**Given**
- two reads of the same list are out at once.

**When**
- the older answer comes while the newer read still runs, or after it failed.

**Then**
- the older answer is used: an older list is better than none;
- if the newer read failed, the failure is still said.

**Limits:** That the read asked later wins is Cithara's own rule, because Subsonic has no list version.

### BS-000-203: A change of the user refuses every read sent before it

| | |
| --- | --- |
| **Rule** | [003-6](../../architecture/decisions/ADR-003-outcomes-and-answers.md), [003-4](../../architecture/decisions/ADR-003-outcomes-and-answers.md), [005-2](../../architecture/decisions/ADR-005-refresh.md). Decided by the maintainer on 2026-12-28 |
| **State** | Partially compliant |
| **Coverage** | Incomplete |
| **Open work** | correction planned |
| **Scenarios** | `PlaylistPageRefreshTest`, `PlaylistPageEditEndedTest`, `PlaylistPageReopenDuringPullTest`, `PodcastLateAnswerTest`, `RadioStaleListReadTest`, `Gap: one rare order is not tested` |

**Given**
- a read is out;
- the user changes the list, and the change is delivered or given up.

**When**
- the answer of that read arrives.

**Then**
- the answer is not used, on the screen or in what is saved, also when a newer read has failed;
- the page does not go back to the list from before the change; without a list it stays empty, with "Retry".

**Limits:** A change of another playlist can make the app ask once more (accepted). A change that still waits: 003-4. That the read asked later wins is Cithara's own rule, because Subsonic has no list version.

### BS-000-204: The same order for what is shown and what is saved

| | |
| --- | --- |
| **Rule** | [003-6](../../architecture/decisions/ADR-003-outcomes-and-answers.md), [003-5](../../architecture/decisions/ADR-003-outcomes-and-answers.md), [005-2](../../architecture/decisions/ADR-005-refresh.md). Decided by the maintainer on 2026-12-28 |
| **State** | Partially compliant |
| **Coverage** | Incomplete |
| **Open work** | correction planned |
| **Scenarios** | `RadioStaleListReadTest`, `PlaylistRepositoryServerScopeTest`, `PlaylistRepositoryAddReadFirstTest`, `Gap: some rare orders of answers are not tested` |

**Given**
- two reads of the radio stations, or of one playlist, are out at once.

**When**
- the older answer comes last.

**Then**
- the saved list stays the newer one, and is what is shown offline;
- the overtaken read is not a failure: the newer list is there.

**Limits:** Library lists in the database have one read at a time, so two answers cannot cross. That the read asked later wins is Cithara's own rule, because Subsonic has no list version.

### BS-000-206: The same order on the other screens

| | |
| --- | --- |
| **Rule** | [003-6](../../architecture/decisions/ADR-003-outcomes-and-answers.md), [005-2](../../architecture/decisions/ADR-005-refresh.md). Decided by the maintainer on 2026-12-28 |
| **State** | Compliant |
| **Coverage** | Incomplete |
| **Open work** | test planned |
| **Scenarios** | `DiscoverySectionTest`, `AlbumListPageViewModelTest`, `SongListPageViewModelTest`, `FolderPagesPullTest`, `PullDefectsTest`, `Gap: an older answer after a newer one is not tested for album notes and artist details and top songs` |

**Given**
- two reads of the same list are out at once.

**When**
- the answers come in any order.

**Then**
- the user sees the same as in BS-000-201 and 202.

**Limits:** That the read asked later wins is Cithara's own rule, because Subsonic has no list version.

### BS-000-207: A change made elsewhere while a pull runs

| | |
| --- | --- |
| **Rule** | Decided by the maintainer on 2026-12-29 |
| **State** | Compliant |
| **Coverage** | Missing |
| **Open work** | test planned |
| **Scenarios** | `Gap: no test of this case` |

**Given**
- a slow pull of a playlist runs;
- another device or program changes the playlist.

**When**
- the user leaves the page and opens it again before the answer.

**Then**
- the running read is joined, so the older list can show, without a message;
- the next opening or pull shows the change.

### BS-000-208: The words name the cause

| | |
| --- | --- |
| **Rule** | [005-2](../../architecture/decisions/ADR-005-refresh.md) |
| **State** | Partially compliant |
| **Coverage** | Adequate |
| **Open work** | correction planned; test required first |
| **Scenarios** | `PullAllScreensTest`, `PullControllerTest`, `NoListReasonTest`, `FailureCauseTest`, `ServerReachabilityOkHttpTest`, `PullScreensBehaviourTest`, `PullWithTheAppsClientTest` |

**Given**
- no part of the pull was refreshed.

**When**
- the last request has ended.

**Then**
- the message is the first that fits: "No connection"; "Can't connect securely to the server"; "Can't find the server"; "Can't reach the server"; "The server isn't answering" when a connection was made;
- an error, an unreadable answer or a missing list: "Couldn't update";
- a failed pull of a folder that shows content keeps the content usable and shows one bar, with the message above that fits and "Try again". For a folder that was deleted on the server it is "Couldn't update", and no further line in the page is required beside the bar;
- an empty page says it in the page, with "Retry";
- a read that the app starts by itself stays quiet (005-3).

**Limits:** Radio and the podcast screens may say their own words in the page. After more than three seconds without a connection: BS-005-013.

### BS-000-209: The user changes something while a pull runs

| | |
| --- | --- |
| **Rule** | [005-2](../../architecture/decisions/ADR-005-refresh.md), [003-4](../../architecture/decisions/ADR-003-outcomes-and-answers.md) |
| **State** | Compliant |
| **Coverage** | Adequate |
| **Open work** | none |
| **Scenarios** | `PullAllScreensTest`, `PullScreensBehaviourTest`, `PlaylistPageRefreshTest` |

**Given**
- a pull runs.

**When**
- the user sets a heart, edits a playlist or a listening position is confirmed;
- the answer would undo it.

**Then**
- the user's change stays;
- "Not everything was refreshed" if something else was refreshed, otherwise "Couldn't update", with "Try again";
- it is never called a change of the library.

**Limits:** a playlist page whose edit still waits shows the edit and says nothing.

### BS-000-210: The server is scanning its library

| | |
| --- | --- |
| **Rule** | [005-2](../../architecture/decisions/ADR-005-refresh.md) |
| **State** | Compliant |
| **Coverage** | Adequate |
| **Open work** | none |
| **Scenarios** | `PullAllScreensTest`, `PullControllerTest` |

**Given**
- the server scans or changes its library.

**When**
- the user pulls.

**Then**
- the bar says that the library is being scanned or changed, that the refresh is not complete, and to try later; it has no "Try again";
- with nothing saved the page says "The library is changing", with "Retry".

### BS-000-211: "Try again" and "Retry"

| | |
| --- | --- |
| **Rule** | [005-2](../../architecture/decisions/ADR-005-refresh.md) |
| **State** | Compliant |
| **Coverage** | Adequate |
| **Open work** | none |
| **Scenarios** | `PullAllScreensTest`, `PullControllerTest`, `PodcastRetryAfterPullTest` |

**Given**
- a pull has failed, wholly or in part.

**When**
- the user taps the button.

**Then**
- "Try again" in the bar asks only the parts that did not succeed;
- "Retry" in an empty page pulls the whole screen; "Retry" of a podcast section asks that list only;
- the spinner has three seconds from the tap;
- no button is offered while the request runs.

### BS-000-212: The message lives as long as the screen

| | |
| --- | --- |
| **Rule** | [005-2](../../architecture/decisions/ADR-005-refresh.md) |
| **State** | Compliant |
| **Coverage** | Adequate |
| **Open work** | none |
| **Scenarios** | `PullAllScreensTest`, `PullBindingTest`, `PullRealScreensTest` |

**Given**
- a pull runs or its message is shown.

**When**
- the user leaves, turns the phone, or sends the app to the background.

**Then**
- leaving, also to another tab, removes the message and nothing is said later; answers are still applied;
- after a rotation or on the return from the background, a message not yet seen is shown, once;
- a new pull takes the old message away.

**Limits:** coming back before the pull fails: no bar, only the line "Couldn't update".

### BS-000-213: The server, account or folder changes during a pull

| | |
| --- | --- |
| **Rule** | [005-2](../../architecture/decisions/ADR-005-refresh.md), [004-1](../../architecture/decisions/ADR-004-server-and-account-isolation.md) |
| **State** | Compliant |
| **Coverage** | Adequate |
| **Open work** | none |
| **Scenarios** | `PullControllerTest`, `PullScreensBehaviourTest`, `PodcastLateAnswerTest` |

**Given**
- a pull runs.

**When**
- the user changes server, account or music folder.

**Then**
- the pull ends without a word;
- its answers are not shown under the new server, account or folder.

**Limits:** See also BS-004-003.

### BS-000-214: The message can be read

| | |
| --- | --- |
| **Rule** | [005-2](../../architecture/decisions/ADR-005-refresh.md) |
| **State** | Compliant |
| **Coverage** | Adequate |
| **Open work** | none |
| **Scenarios** | `PullBindingTest` |

**Given**
- a pull has something to say.

**When**
- the bar is shown, in any of the 19 languages, at normal or double text size, also in a split screen.

**Then**
- the whole text is visible, inside the window, in the app's one place for messages.

**Limits:** Only this bar is covered, not other message bars. Speech of the screen reader was never verified.

### BS-000-215: How long the message about a scan stays

| | |
| --- | --- |
| **Rule** | [005-2](../../architecture/decisions/ADR-005-refresh.md) |
| **State** | Non-compliant |
| **Coverage** | Missing |
| **Open work** | correction planned |
| **Scenarios** | `Gap: the reading time of this message is not tested` |

**Given**
- a pull ended while the server scans.

**When**
- the bar without a button is shown.

**Then**
- it stays for five seconds.

**Limits:** Five seconds is a future aim, not what is built, and no official figure.

### BS-000-216: Later pages of a genre after a pull

| | |
| --- | --- |
| **Rule** | [005-1](../../architecture/decisions/ADR-005-refresh.md) |
| **State** | Not verified |
| **Coverage** | Missing |
| **Open work** | verification planned; test required first |
| **Scenarios** | `GenreLaterPagesAfterPullTest`, `Gap: the rule waits for a measurement; until then a test records what happens and asserts nothing about it` |

**Given**
- the user has pulled the songs of a genre;
- the server called its earlier answers still valid.

**When**
- the user scrolls to the next page.

**Then**
- the page comes from the server;
- only if that is not sustainable, by the criterion below, it may come from the stored copy, with the stated risk of missing or duplicate titles.

**Limits:** Conditional on a measurement. Criterion: the page comes from the server if, on each of the five servers, three further pages loaded after a pull cost at most one request for each page, none of them waits longer than the pull's own limits, and the change needs no new stored state and no new component. If one of the three fails, the stored copy may be used, with the risk of titles missing or shown twice across pages until the next pull. Until the measurement, neither clause can be tested as the binding one.

### BS-000-217: A server without shares is not a failed part

| | |
| --- | --- |
| **Rule** | [005-2](../../architecture/decisions/ADR-005-refresh.md) |
| **State** | Non-compliant |
| **Coverage** | Missing |
| **Open work** | correction planned |
| **Scenarios** | `Gap: no test of this case` |

**Given**
- music sharing is on;
- the server has no shares.

**When**
- the user pulls Home and the rest succeeds.

**Then**
- no message is shown.

### BS-000-218: Waiting changes are sent after an answered pull

| | |
| --- | --- |
| **Rule** | [005-1](../../architecture/decisions/ADR-005-refresh.md), [005-2](../../architecture/decisions/ADR-005-refresh.md) |
| **State** | Compliant |
| **Coverage** | Adequate |
| **Open work** | none |
| **Scenarios** | `PullControllerTest`, `PullBindingTest` |

**Given**
- changes of the user wait to be sent.

**When**
- the user pulls and every part got an answer without an error.

**Then**
- the waiting changes are sent, once for each pull;
- the refresh itself removes or alters none of them (ADR-005, "Where it applies").

**Limits:** See also BS-002-009.

### BS-000-301: An interrupted save of a resume position is finished at the next start

| | |
| --- | --- |
| **Rule** | [002-1](../../architecture/decisions/ADR-002-outgoing-changes.md), [002-6](../../architecture/decisions/ADR-002-outgoing-changes.md). Decided by the maintainer on 2026-12-29 |
| **State** | Compliant |
| **Coverage** | Adequate |
| **Open work** | none |
| **Scenarios** | `ResumePositionRecoveryAtStartTest`, `E2E024ResumeProcessEndTest` |

**Given**
- the app ended after the position was saved on the phone, before its note was saved.

**When**
- the user opens the app again.

**Then**
- the newest position is sent once, to the account it belongs to;
- another account gets nothing;
- something already finished does not come back.

### BS-000-302: Offline, no delivery is attempted

| | |
| --- | --- |
| **Rule** | [001-3](../../architecture/decisions/ADR-001-offline-first.md). Decided by the maintainer on 2026-12-29 |
| **State** | Compliant |
| **Coverage** | Incomplete |
| **Open work** | test planned |
| **Scenarios** | `OutboxWorkerOfflineTest`, `FavoriteOutboxProcessorTest`, `INTEG027Suite`, `Gap: playlists while the app is open are not tested` |

**Given**
- the app knows that it is offline;
- a change is made, or a delivery is triggered, while it is offline.

**When**
- the user makes a change, or a background job wants to deliver.

**Then**
- nothing is sent;
- no failed attempt is counted;
- no later attempt is scheduled; the return of the connection starts the delivery (BS-002-011).

**Limits:** a retry scheduled earlier: BS-000-303.

### BS-000-303: A scheduled attempt finds the server still away

| | |
| --- | --- |
| **Rule** | [001-4](../../architecture/decisions/ADR-001-offline-first.md). Decided by the maintainer on 2026-12-29 |
| **State** | Compliant |
| **Coverage** | Adequate |
| **Open work** | none |
| **Scenarios** | `HeldRetryWakeUpTest`, `OutboxRetryDueTest` |

**Given**
- a change failed while the app was online, so a later attempt was scheduled;
- the app has gone offline since.

**When**
- the time of that attempt comes.

**Then**
- the app asks the server once whether it is there;
- without an answer it sends no change, counts one attempt and schedules the next, up to the limit of BS-002-009: at most 8 small requests.

**Limits:** A bounded exception to BS-000-302, only for an attempt that was already scheduled; it extends to nothing else.

### BS-000-304: Background jobs only synchronize

| | |
| --- | --- |
| **Rule** | Decided by the maintainer on 2026-12-29 |
| **State** | Partially compliant |
| **Coverage** | Missing |
| **Open work** | correction planned |
| **Scenarios** | `Gap: no test of this rule` |

**Given**
- the app is not open;
- Android runs one of these jobs.

**When**
- the job sends changes or refreshes the library.

**Then**
- it starts no playback, no download and no foreground service;
- this holds also when the job sends a like: it starts no new download;
- the download of an album or artist liked while the app was closed, with "Sync starred albums" or "Sync starred artists" on, starts when the app is next opened;
- it runs as ordinary, not urgent, work;
- the refresh changes saved lists only, and no notification of ongoing work appears.

**Limits:** The rule holds as written, without an exception for likes.

### BS-000-305: Discard, Retry and Undo of a playlist change that is being sent

| | |
| --- | --- |
| **Rule** | [002-2](../../architecture/decisions/ADR-002-outgoing-changes.md), [002-4](../../architecture/decisions/ADR-002-outgoing-changes.md). Decided by the maintainer on 2026-12-19 |
| **State** | Compliant |
| **Coverage** | Adequate |
| **Open work** | none |
| **Scenarios** | `PlaylistHeldRequestActionsTest`, `OutboxClaimCommitTest`, `OutboxDiscardTest` |

**Given**
- a change is being sent, or its outcome is being checked.

**When**
- the user taps Discard, Retry or Undo for it.

**Then**
- the app answers at once, without waiting for the server;
- it says that this is not possible now, and never that the change was cancelled;
- the change stays and ends with its own answer.

### BS-000-306: Discard of a like that is being sent

| | |
| --- | --- |
| **Rule** | Decided by the maintainer on 2026-12-29 |
| **State** | Non-compliant |
| **Coverage** | Missing |
| **Open work** | correction planned |
| **Scenarios** | `Gap: no test of this case` |

**Given**
- a like is being sent.

**When**
- the user discards it in the list of waiting changes.

**Then**
- the app does not say that the like or unlike was cancelled as long as its outcome is uncertain, as BS-000-305 says for the other changes.

### BS-000-307: The user can see what still waits

| | |
| --- | --- |
| **Rule** | Decided by the maintainer on 2026-12-29 |
| **State** | Compliant |
| **Coverage** | Adequate |
| **Open work** | none |
| **Scenarios** | `UnsentChangesListTest#theListNamesTheKindTheItemAndTheStateOfEachChange`, `UnsentChangesListTest#anItemRoomDoesNotKnowShowsTheKindAloneAndNeverAnIdOrAnAddress`, `UnsentChangesListTest#otherServersAndTheBookkeepingRowsOfTheOutboxAreNotListed`, `UnsentChangesListTest#anItemLikedSeveralTimesIsOneChangeAndTheNewestWins`, `UnsentChangesListTest#everyOutboxStateIsOneOfTheFiveStatesAPersonSees`, `UnsentChangesListTest#changesStoredAsRefusedForNotBeingSupportedAreStillShownAndCanBeTriedAgain`, `UnsentChangesListTest#playlistRowsNameThePlaylistFromRoomOrFromTheCreation`, `UnsentChangesListTest#theReasonOfAStationRowReachesTheListAndItsLabel`, `UnsentChangesCountTest`, `PendingChangesViewModelTest`, `PendingChangeStateLabelTest`, `Gap: Retry for every refused change is not tested` |

**Given**
- changes of the active server wait.

**When**
- the user opens the list of waiting changes.

**Then**
- each change is listed once, with its kind, the name of the item and its state: waiting, needs sign-in, not accepted, not confirmed or conflict;
- no internal id or address is shown;
- Discard is offered for each; for a refused change also Retry (BS-003-006); for one that is not confirmed, Retry only where a repeat is safe.

**Limits:** Shares, podcasts and radio say "waiting to sync" also when the app is online and sends at once (G-12). Refused changes without Retry are counted in BS-003-006. Radio names more states: BS-000-709.

### BS-000-308: A song that is in the queue twice is sent twice

| | |
| --- | --- |
| **Rule** | Decided by the maintainer on 2026-12-23 |
| **State** | Compliant |
| **Coverage** | Adequate |
| **Open work** | none |
| **Scenarios** | `QueueEditDurabilityTest`, `INTEG029Suite` |

**Given**
- a song is in the queue more than once.

**When**
- the queue is edited and sent.

**Then**
- the server gets every entry, in the order of the phone.

**Limits:** LMS does not keep a saved queue as it was sent. With the plain `savePlayQueue` request the server cannot be told which of two equal entries is current; a server that declares the OpenSubsonic extension `indexBasedQueue` can be told by position. The queue itself, with removing one of two entries and one play for one listening: BS-000-716.

### BS-000-309: A save during playback never replaces a newer edit

| | |
| --- | --- |
| **Rule** | [002-4](../../architecture/decisions/ADR-002-outgoing-changes.md). Decided by the maintainer on 2026-12-29 |
| **State** | Compliant |
| **Coverage** | Adequate |
| **Open work** | none |
| **Scenarios** | `QueueEditDurabilityTest` |

**Given**
- music plays, so the app also saves the queue from time to time.

**When**
- the user edits the queue at the same moment.

**Then**
- the edited queue stays and is the one that is sent;
- an older state of the player never replaces it.

### BS-000-310: An emptied queue is not sent

| | |
| --- | --- |
| **Rule** | Decided by the maintainer on 2026-12-29 |
| **State** | Compliant |
| **Coverage** | Adequate |
| **Open work** | none |
| **Scenarios** | `QueueSnapshotEditTest`, `QueueEditDurabilityTest` |

**Given**
- "Sync play queue" is on.

**When**
- the queue becomes empty.

**Then**
- nothing is sent, and the server keeps its queue;
- a queue change that already waited stays, also through sign-out;
- only when the user clears the queue is a waiting change dropped, but not one that is a question to the user or is being sent.

### BS-000-311: No second way to deliver changes is added

| | |
| --- | --- |
| **Rule** | [002-5](../../architecture/decisions/ADR-002-outgoing-changes.md). Decided by the maintainer on 2026-12-20 |
| **State** | Compliant |
| **Coverage** | Manual review required |
| **Open work** | test planned |
| **Scenarios** | `Review` |

**Given**
- somebody changes how the app sends changes.

**When**
- the change is planned or reviewed.

**Then**
- the existing outbox is used;
- without a new decision nobody merges the sender of playlists into the common one, or adds a shared version counter, a general framework for conflicts, a further change of the database or another retry mechanism.

### BS-000-401: Song added to a playlist that changed elsewhere (the phone holds its songs)

| | |
| --- | --- |
| **Rule** | [003-1](../../architecture/decisions/ADR-003-outcomes-and-answers.md) |
| **State** | Non-compliant |
| **Coverage** | Incomplete |
| **Open work** | correction planned; test required first |
| **Scenarios** | `PlaylistAddToChangedTest#aSongIsAddedWithoutAQuestionToAListChangedElsewhere`, `PlaylistAddToChangedTest#withDuplicatesOffASongTheReadShowsAlreadyThereIsLeftOut`, `PlaylistAddToChangedTest#afterALostReplyTheServerIsReadBeforeTheSongIsSentAgain`, `PlaylistAddToChangedTest#aSongWhoseConfirmationIsMissingIsNotSentAgainBlindly`, `PlaylistTracksOutboxTest#lostAppendResponseNeverReplaysEvenIfServerNowMatches`, `Gap: that the user is asked when the doubt remains after the server was read again has no test; today the question comes without that read` |

**Given**
- the phone holds the songs of the playlist;
- another device added, removed or moved songs.

**When**
- the user adds a song.

**Then**
- the song is added to the playlist as it is on the server, without a question, whatever the other device changed;
- what the other device changed stays;
- the song's place in the playlist is not promised;
- when the confirmation is missing, the app checks the server before it sends the song again, and asks the user if the doubt remains;
- with "allow duplicates" off, a song that this read shows as already present is left out.

**Limits:** Duplicates: if both devices add the same song, it can be in the playlist twice; with "allow duplicates" off, a song added elsewhere between the app's read and its addition can still double. A playlist that no longer exists: BS-000-407. After a lost reply the app keeps the change and asks the user, and it does not send the song again. Tests show that much. It does not read the server first, so the question after that read comes with the correction and has no test yet.

### BS-000-402: Song added to a playlist whose songs the phone does not hold

| | |
| --- | --- |
| **Rule** | Decided by the maintainer on 2026-12-29 |
| **State** | Partially compliant |
| **Coverage** | Incomplete |
| **Open work** | correction planned; test required first |
| **Scenarios** | `PlaylistTracksOutboxTest#firstAppendWithoutSavedBaseReadsFreshAndSendsOnlyNewOccurrences`, `PlaylistRepositoryAddReadFirstTest`, `INTEG029Suite#aPlaylistRenamedExtendedAndTrimmedOnThePhoneEndsAsTheLastIntentOnTheServer`, `PlaylistAddToChangedTest#aPlaylistNeverLoadedIsReadAndTheSongsNotThereAreAddedWithoutAQuestion`, `PlaylistAddToChangedTest#afterALostReplyAPlaylistNeverLoadedIsReadBeforeTheSongIsSentAgain`, `PlaylistAddToChangedTest#aSongWhoseConfirmationIsMissingIsNotSentAgainBlindly`, `PlaylistTracksOutboxTest#lostAppendResponseNeverReplaysEvenIfServerNowMatches`, `Gap: that the user is asked when the doubt remains after the server was read again has no test; today the question comes without that read` |

**Given**
- the phone has never loaded the playlist.

**When**
- the user adds a song.

**Then**
- the app reads the playlist, then adds the song, without a question; its place is not promised;
- with "allow duplicates" off, songs that are already there are left out;
- when the confirmation is missing, the app checks the server before it sends the song again, and asks the user if the doubt remains.

**Limits:** The same rule as BS-000-401, so that the user need not know whether the phone holds the songs. That a song goes to the end is observed, not promised by the protocol. Another device can add the same song between the app's read and its addition: it can then be there twice, also with "allow duplicates" off. After a lost reply the app keeps the change and asks the user, and it does not send the song again. Tests show that much. It does not read the server first, so the question after that read comes with the correction and has no test yet.

### BS-000-403: Song removed while others were only added at the end

| | |
| --- | --- |
| **Rule** | Decided by the maintainer on 2026-12-29 |
| **State** | Compliant |
| **Coverage** | Adequate |
| **Open work** | none |
| **Scenarios** | `PlaylistTracksOutboxTest#queuedRemovalsPreserveServerAppendsAndOccurrences`, `PlaylistTracksOutboxTest#removalOnlyEditorSavePreservesAppendedTail` |

**Given**
- another device only added songs at the end.

**When**
- the user removes a song.

**Then**
- exactly that entry is removed, by itself, also if the song is in the list twice;
- the added songs stay.

**Limits:** Compatible changes are both applied; incompatible ones: BS-000-404. Subsonic has no version of an item and no condition on a write: a change made between the app's last read and its write can escape the comparison. For a removal this means: the server removes by position, so if the playlist changes between the app's read and its removal, the position can hit another song.

### BS-000-404: Songs removed or reordered in a playlist changed in another way

| | |
| --- | --- |
| **Rule** | Decided by the maintainer on 2026-12-29 |
| **State** | Compliant |
| **Coverage** | Adequate |
| **Open work** | none |
| **Scenarios** | `PlaylistTracksOutboxTest#concurrentReorderBlocksOldIndexWithoutSendingAWrite`, `PlaylistTracksOutboxTest#editorRemovalWithAmbiguousDuplicatesStillConflicts`, `PlaylistTracksOutboxTest#resolvingConflictWithServerVersionSavesFreshSummary`, `PlaylistTracksOutboxTest#resolvingConflictedRemovalKeepsProvableAppends` |

**Given**
- another device removed or moved songs, or it is unclear which of two equal entries is meant.

**When**
- the user removes or reorders songs.

**Then**
- nothing is sent; the user chooses **Use server version** or **Apply my edit**;
- **Apply my edit** may write over the other change, and the text says so;
- naming the two choices, with a sentence that says what was changed elsewhere, is what "both versions are shown" asks for.

**Limits:** If the server cannot keep the playlist's visibility while the songs are written, the choice of BS-000-740 is offered. If it is not known to replace a playlist by an empty one safely, the user is told so, the change is kept, and only **Use server version** is offered. Subsonic has no version of an item and no condition on a write: a change made between the app's last read and its write can escape the comparison. The confirmed principle: sending is suspended, both versions are shown, and the user is asked which one to apply.

### BS-000-405: Playlist renamed or made public or private, also changed elsewhere

| | |
| --- | --- |
| **Rule** | Decided by the maintainer on 2026-12-29 |
| **State** | Compliant |
| **Coverage** | Adequate |
| **Open work** | none |
| **Scenarios** | `PlaylistRenameVisibilityTest#aRenameSendsTheNameAloneAndNeverTheVisibility`, `PlaylistRenameVisibilityTest#aRenameOfAPlaylistThePhoneKnowsAsPrivateSendsNoVisibility`, `AmpacheVisibilityTest#aRenameThatCannotKeepAPublicPlaylistPublicWaitsAndSaysWhy`, `PlaylistVisibilityDeliveryTest#aChangeBetweenTheReadAndTheWriteStaysWhereTheServerKeepsIt`, `PlaylistVisibilityDeliveryTest#anEditThatNamesAVisibilityAsksOnlyWhenItWouldOverwriteOneThePhoneDidNotKnow`, `PlaylistVisibilityDeliveryTest#aSongAddedWithTheSwitchAsksBeforeItOverwritesAPrivacyChosenElsewhere`, `PlaylistVisibilityDeliveryTest#rowsSavedByAnEarlierVersionAreReadAndNeverPublishByThemselves`, `PlaylistVisibilityDecisionTest#aChangeOverAVisibilityThePhoneDidNotKnowWaitsExceptWhereTheFieldIsIgnored`, `PlaylistRenameVisibilityTest#theUsersNameReplacesANameGivenElsewhereWithoutAQuestion`, `INTEG029Suite#aSongAddedAsPublicToAPlaylistMadePrivateElsewhereIsAskedAndEitherAnswerIsKept`, `PlaylistVisibilityDeliveryTest#aSongAddedWithTheSwitchAsksAgainAfterRetryOrApplyMyEdit` |

**Given**
- another device renamed the playlist, or changed its visibility;
- the phone does not know it.

**When**
- the user renames it, or makes it public or private.

**Then**
- the user's name replaces the other one, without a question;
- a rename leaves the visibility untouched, also when it was changed elsewhere (on Ampache within the limits of BS-000-713);
- if the visibility the user means to change was changed elsewhere, the app asks before it overwrites it;
- a change queued by an earlier version, which does not hold the visibility the phone knew, asks before it makes a private playlist public.

**Limits:** Only the name follows the last change without a question: a named exception to the principle of BS-000-404. Subsonic has no version of an item and no condition on a write: a change made between the app's last read and its write can escape the comparison. Such a change of the visibility can be overwritten with the one the user has set. The user makes a playlist public with the switch in the dialog that adds songs, and public or private with the choice of BS-000-740. No other screen changes the visibility. Where the server does not state the visibility, the accepted limit of BS-000-740 applies.

### BS-000-406: Something deleted on the phone was changed elsewhere

| | |
| --- | --- |
| **Rule** | Decided by the maintainer on 2026-12-29 |
| **State** | Non-compliant |
| **Coverage** | Missing |
| **Open work** | correction planned |
| **Scenarios** | `Gap: no test of the comparison and of the question` |

**Given**
- the user asked to delete a playlist, a radio station or a podcast;
- the deletion has not been sent yet, for example because it was asked offline.

**When**
- the deletion is about to be sent.

**Then**
- when the phone holds what the user saw when they asked, the app first reads the item's current state on the server and compares the two;
- unchanged: the deletion is sent, without another question;
- changed elsewhere: the deletion is not sent. The app says that the change made elsewhere would be lost and offers two choices: keep the item, or delete it. Example of the maintainer: a playlist deleted offline to which someone added songs meanwhile; when the network returns, «Mantieni playlist» or «Elimina»;
- when the phone does not hold the state it needs to tell whether the item was changed elsewhere, and the item still exists on the server, the deletion is not sent until the user has confirmed it; the app explains that it cannot tell whether the item was changed;
- if the comparison cannot be completed because of a temporary failure of the connection or of the server, the deletion keeps waiting;
- for a podcast, only what a person did on another device counts as a change made elsewhere: an episode removed, or downloaded on the server. Episodes that arrive by themselves do not count;
- the question is shown in the list of waiting changes and with the item itself; while it waits, the item shows again, marked;
- "keep" gives up the waiting deletion and restores the server's item; "delete" sends the deletion;
- if the item is reliably confirmed as already deleted on the server, the deletion counts as done, by the existing rules for a successful removal (BS-000-416; for a radio station BS-003-002);
- revoking a share link is a separate case: it is sent without this comparison and without another confirmation, and the resolution of a conflict never delays it, so that public access is never prolonged.

**Limits:** Subsonic has no version of an item and no condition on a deletion: a change made between the app's last read and the deletion can escape the comparison and is then lost without a question. This holds for playlists, radio stations and podcasts. The two choices are the maintainer's words in Italian; the texts of the question, of the explanation and of the choices in the app's languages are approved before they are built.

### BS-000-407: The playlist no longer exists on the server

| | |
| --- | --- |
| **Rule** | [003-2](../../architecture/decisions/ADR-003-outcomes-and-answers.md) |
| **State** | Compliant |
| **Coverage** | Adequate |
| **Open work** | none |
| **Scenarios** | `PlaylistMissingMetadataTest`, `PlaylistMetadataOutboxTest`, `PlaylistChangesCardTextTest` |

**Given**
- changes of a playlist wait.

**When**
- the server says clearly that the playlist does not exist.

**Then**
- the card says "Playlist deleted on the server" and offers **Discard changes**, also without a connection;
- a proxy error, a failed read or an unclear answer never counts as "deleted";
- what the user entered stays visible until they discard it.

**Limits:** a waiting deletion of the playlist is another case: there "already gone" counts as done (BS-000-406).

### BS-000-408: Radio station edited that was changed elsewhere

| | |
| --- | --- |
| **Rule** | Decided by the maintainer on 2026-12-29 |
| **State** | Partially compliant |
| **Coverage** | Incomplete |
| **Open work** | correction planned |
| **Scenarios** | `RadioOutboxTest#discardDropsAConflictingEditAndTheStationShowsTheServerVersion`, `Gap: the choice between the two versions and a station deleted elsewhere are not tested` |

**Given**
- another device changed or deleted the station.

**When**
- the user's edit is about to be sent.

**Then**
- the edit is not sent;
- if the station was changed, both versions are shown and the user chooses which one to apply;
- an address changed elsewhere is never replaced by the old one silently, for example when the user only renamed the station;
- if the station was deleted elsewhere, the app says that it was deleted on the server and offers to discard the edit, as for a playlist that is gone (BS-000-407).

**Limits:** An update of a station carries name and address together, so writing one always writes the other. Subsonic has no version of an item and no condition on a write: a change made between the app's last read and its write can escape the comparison.

### BS-000-409: Share edited that was changed elsewhere, first attempt

| | |
| --- | --- |
| **Rule** | Decided by the maintainer on 2026-12-29 |
| **State** | Non-compliant |
| **Coverage** | Missing |
| **Open work** | correction planned |
| **Scenarios** | `Gap: no test has another value on the server at the first attempt` |

**Given**
- another device changed the description or expiry.

**When**
- the user edits the share.

**Then**
- a new description leaves the expiry untouched, also when it was changed elsewhere;
- if the expiry the user means to change was changed elsewhere, the app asks before it overwrites it;
- the user's description replaces one that was changed elsewhere, without a question: the last change wins for a description, and the expiry stays protected by the two clauses above.

**Limits:** Subsonic has no version of an item and no condition on a write: a change made between the app's last read and its write can escape the comparison. An edit whose reply was lost: BS-000-410.

### BS-000-410: Share edit whose reply was lost

| | |
| --- | --- |
| **Rule** | [003-1](../../architecture/decisions/ADR-003-outcomes-and-answers.md), [003-3](../../architecture/decisions/ADR-003-outcomes-and-answers.md) |
| **State** | Compliant |
| **Coverage** | Adequate |
| **Open work** | none |
| **Scenarios** | `ShareEditUnknownOutcomeTest` |

**Given**
- an edit may have arrived.

**When**
- the app tries again.

**Then**
- it reads the shares first: the wanted value is done; an earlier value of the user or the one before is sent once more;
- any other value is not overwritten: "Changed on the server. Retry writes your version over it.";
- **Retry** applies the user's edit, **Discard** keeps the server's;
- without a complete list nothing is sent.

**Limits:** Another device can still write between the read and the write; this is the protocol limit that BS-000-406 names. The first attempt: BS-000-409. See also BS-007-010.

### BS-000-411: The play queue was changed on another device

| | |
| --- | --- |
| **Rule** | Decided by the maintainer on 2026-12-29 |
| **State** | Partially compliant |
| **Coverage** | Incomplete |
| **Open work** | correction planned |
| **Scenarios** | `QueueSnapshotOutboxTest`, `QueueConflictPromptTest`, `INTEG029Suite#aQueueChangedByAnotherClientIsNotOverwrittenByAnEdit`, `Gap: two known cases have no test` |

**Given**
- "Sync play queue" is on, and a queue was exchanged before;
- another device saved a different queue.

**When**
- the phone wants to save its own.

**Then**
- nothing is overwritten; "The play queue on the server changed" leads to **Keep this device** / **Keep server copy**;
- playback continues;
- before **Keep this device** is carried out, the server is read again.

**Limits:** Before the first exchange the phone's queue replaces the server's (ADR-002). LMS does not keep the order, so a save ends in this question there. Subsonic has no version of an item and no condition on a write: a change made between the app's last read and its write can escape the comparison.

### BS-000-412: One attempt is one request

| | |
| --- | --- |
| **Rule** | [003-1](../../architecture/decisions/ADR-003-outcomes-and-answers.md) |
| **State** | Compliant |
| **Coverage** | Adequate |
| **Open work** | test required first |
| **Scenarios** | `OutboxWriteClientTest#everyAttemptIsOneWriteAtTheServer`, `OutboxWriteClientTest#aBlockedRepeatAfter421WaitsAndOneAfterAnotherStatusStaysUnknown`, `PlayReportOutboxWireTest#theHttpClientPutsOneReportOnTheWire`, `OutboxWriteWireTest` |

**Given**
- a change is sent.

**When**
- the connection breaks, or the answer is a redirect, 408, 421, or a 503 that asks to repeat at once.

**Then**
- the server receives the request once;
- a redirect is not followed; the app names the new address;
- only the outbox makes another attempt, later.

**Limits:** Direct requests (share link, scan) use the normal client (RC-12). See also BS-002-016.

### BS-000-413: Answers that say "not handled" wait

| | |
| --- | --- |
| **Rule** | [003-3](../../architecture/decisions/ADR-003-outcomes-and-answers.md) |
| **State** | Compliant |
| **Coverage** | Adequate |
| **Open work** | none |
| **Scenarios** | `WriteOutcomeTableTest#aRequestTheServerDidNotHandleWaits`, `WriteOutcomeTableTest#aConnectionThatCannotBeMadeKeepsTheChangeWaiting` |

**Given**
- a change was sent.

**When**
- the answer is 421, 425 or 429, or no connection could be made.

**Then**
- the change waits and is sent again later;
- a new station answered with 429 is "Not confirmed" instead.

### BS-000-414: Gateway errors and redirects for a change that may be repeated

| | |
| --- | --- |
| **Rule** | [003-3](../../architecture/decisions/ADR-003-outcomes-and-answers.md) |
| **State** | Compliant |
| **Coverage** | Adequate |
| **Open work** | none |
| **Scenarios** | `OutboxWriteClientTest` |

**Given**
- a change that may be repeated was sent.

**When**
- the answer is a redirect, or a 502, 503 or 504 without a Subsonic answer.

**Then**
- the change waits and is sent again, and is never refused;
- songs of a playlist are compared with the server first, so an arrived change is not added twice.

**Limits:** as built, not decided: which statuses count, and that the app also shows the new address after a redirect. The deletion of a playlist, a radio station or a podcast is compared with the server before it is sent: BS-000-406.

### BS-000-415: Any other "4xx" answer

| | |
| --- | --- |
| **Rule** | [003-2](../../architecture/decisions/ADR-003-outcomes-and-answers.md), [003-3](../../architecture/decisions/ADR-003-outcomes-and-answers.md) |
| **State** | Partially compliant |
| **Coverage** | Adequate |
| **Open work** | correction planned; test required first |
| **Scenarios** | `RadioClassificationAgreementTest`, `RefusedChangeTest#aRefusedChangeIsListedAsNotAcceptedAndNotSentAgainAlsoAfterARestart`, `RefusedChangeTest#discardDropsARefusedChangeOfEveryKindAndNothingMoreIsSent`, `RefusedChangeTest#retrySendsARefusedChangeOnceMoreAndTheAcceptedChangeLeavesTheList`, `RefusedChangeTest#retryIsOfferedForARefusedPlayNewPlaylistAndNewPodcast`, `RefusedChangeTest#retryIsOfferedForARefusedSongAdditionAndNewStation`, `RefusedChangeTest#aTooLargeAnswerThatNamesATimeKeepsEveryChangeWaiting` |

**Given**
- a change was sent.

**When**
- the answer is a 4xx that no rule explains, for example 413 from a proxy.

**Then**
- the change counts as refused: it is listed as "Not accepted by the server", with **Retry** and **Discard** for every kind of change, and is not repeated by itself;
- except a 413 with `Retry-After`, which is temporary: the change keeps waiting and is never shown as refused (003-3).

**Limits:** Statuses with a rule of their own: BS-000-413, BS-003-008, BS-003-021, and the outcomes that ADR-003 names.

### BS-000-416: A removal answered "not found"

| | |
| --- | --- |
| **Rule** | [003-3](../../architecture/decisions/ADR-003-outcomes-and-answers.md) |
| **State** | Compliant |
| **Coverage** | Adequate |
| **Open work** | none |
| **Scenarios** | `RemovalNotFoundProofTest`, `ShareRevocationTest` |

**Given**
- the user removed something.

**When**
- the server answers "not found".

**Then**
- the removal is done only if a complete fresh list no longer shows the item;
- listed: refused. No usable list: not confirmed.

### BS-000-417: A like of an item the server no longer has

| | |
| --- | --- |
| **Rule** | [003-2](../../architecture/decisions/ADR-003-outcomes-and-answers.md) |
| **State** | Non-compliant |
| **Coverage** | Incomplete |
| **Open work** | correction planned |
| **Scenarios** | `RefusedChangeTest#aLikeOfAnItemTheServerNoLongerHasGoesBackAndIsListedAsNotAccepted`, `Gap: Retry and Discard of such a like are not tested` |

**Given**
- the user liked an item.

**When**
- the server says that it does not exist.

**Then**
- the earlier state is restored: the heart is empty again;
- the refusal is listed in "Changes waiting to sync" as "Not accepted by the server", with **Retry** and **Discard**.

**Limits:** That the heart goes back is also BS-003-005. A like that is discarded while it is being sent: BS-000-306.

### BS-000-501: What the app knows about a server survives a failed check

| | |
| --- | --- |
| **Rule** | [007-2](../../architecture/decisions/ADR-007-servers-and-capabilities.md), [004-3](../../architecture/decisions/ADR-004-server-and-account-isolation.md) |
| **State** | Compliant |
| **Coverage** | Adequate |
| **Open work** | none |
| **Scenarios** | `ServerProfileSurvivalTest`, `ServerProfileRefresherTest`, `ServerProfileStoreTest` |

**Given**
- a server whose software, version and extensions are known.

**When**
- the check fails, is unclear, or is answered from the phone's own copy;
- or the server reports a new version, or the entry is edited or deleted.

**Then**
- a failed check changes nothing, also after a restart of the app;
- a new version without a clear list of extensions clears the old list;
- an edit to another library, or a deletion, removes the profile; an edit that keeps the library keeps it;
- without a success the app tries once at each reconnect, never by a timer.

### BS-000-502: A server that gives no podcast or share list

| | |
| --- | --- |
| **Rule** | [007-3](../../architecture/decisions/ADR-007-servers-and-capabilities.md) |
| **State** | Compliant |
| **Coverage** | Adequate |
| **Open work** | none |
| **Scenarios** | `ShareAndPodcastListAnswerTest`, `HomeViewModelManualRefreshTest`, `PodcastCapabilityTest`, `CarCapabilityAndCoverTest` |

**Given**
- a server without podcasts or shares, or one that sends no usable list.

**When**
- the user opens or refreshes the place.

**Then**
- saved content stays, and the section says it could not be updated;
- with nothing saved: a neutral sentence that the server sent no list, with Retry, and the server is asked again next time;
- the app never says "not supported";
- a really empty list shows the ordinary empty text.

**Limits:** The case of sharing switched on against a server without shares: BS-000-217. Gonic's special form of an empty list: BS-007-009.

### BS-000-503: One meaning of 401 and 403 for a read

| | |
| --- | --- |
| **Rule** | [003-3](../../architecture/decisions/ADR-003-outcomes-and-answers.md), [007-3](../../architecture/decisions/ADR-007-servers-and-capabilities.md) |
| **State** | Compliant |
| **Coverage** | Adequate |
| **Open work** | none |
| **Scenarios** | `AnswerEvidenceClassifierTest`, `RemoteErrorTest`, `LibrarySyncSignInTest`, `QueueReadRefusalTest` |

**Given**
- a read of the server.

**When**
- it is answered 401 or 403, with or without a Subsonic error in the answer.

**Then**
- a specific documented Subsonic code decides, not the HTTP status (code 0 is documented but says nothing);
- without one, 401 asks for a sign-in and 403 is a refusal, not a sign-in problem;
- error 43 asks for no sign-in.

### BS-000-504: The other answers to a read

| | |
| --- | --- |
| **Rule** | [007-3](../../architecture/decisions/ADR-007-servers-and-capabilities.md) |
| **State** | Partially compliant |
| **Coverage** | Adequate |
| **Open work** | correction planned; test required first |
| **Scenarios** | `ApiOutcomeClassifierTest`, `AnswerEvidenceClassifierTest#okStatusIsOk`, `AnswerEvidenceClassifierTest#aFailedAnswerIsClassifiedByItsCode`, `AnswerEvidenceClassifierTest#error0IsAServerErrorWhateverItsMessage`, `AnswerEvidenceClassifierTest#ampachesExactErrorIsAServerError`, `AnswerEvidenceClassifierTest#lmsNotImplementedIsAServerError`, `AnswerEvidenceClassifierTest#gonicViewNotFoundIsNotFound`, `AnswerEvidenceClassifierTest#aFailedAnswerWithoutACodeIsMalformed`, `AnswerEvidenceClassifierTest#noWrapperOrAnUnknownStatusIsMalformed`, `AnswerEvidenceClassifierTest#routeStatusesWithoutASubsonicBodyAreNoRoute`, `AnswerEvidenceClassifierTest#aSubsonicErrorInXmlOnAnErrorStatusIsReadToo`, `AnswerEvidenceClassifierTest#authenticationStatuses`, `AnswerEvidenceClassifierTest#otherStatusesAreHttpErrors`, `AnswerEvidenceClassifierTest#aStatusWithAFailedAnswerWithoutACodeFallsBackToTheStatus`, `AnswerEvidenceClassifierTest#theErrorBodyIsNotConsumed`, `AnswerEvidenceClassifierTest#onlyTheStartOfALargeBodyIsRead`, `AnswerEvidenceClassifierTest#theOnlyIfCachedMissIsCacheOnly`, `AnswerEvidenceClassifierTest#aGatewayTimeoutThatIsNotTheCacheMissIsAnHttpError`, `AnswerEvidenceClassifierTest#exceptions`, `AnswerEvidenceClassifierTest#cancellationAndErrorsAreRethrown`, `AnswerEvidenceClassifierTest#malformedJsonFromTheConverterIsMalformed`, `LibraryRemoteContractTest`, `ReadAnswerTableTest`, `OtherReadAnswersTest`, `ItemAndPlayerReadAnswersTest`, `CarReadAnswerTableTest` |

**Given**
- a read of the server.

**When**
- the answer is an error inside HTTP 200, another HTTP error, unreadable, missing, or only a stored copy.

**Then**
- an error inside HTTP 200 is a failure with the meaning of its code;
- a specific documented code (not code 0) wins over any other HTTP status too;
- an unreadable answer and no answer are failures, never an empty list;
- "only a stored copy" is told apart from an answer of the server.

**Limits:** See also BS-003-021.

### BS-000-505: Sign-in when the server refuses the token

| | |
| --- | --- |
| **Rule** | [007-3](../../architecture/decisions/ADR-007-servers-and-capabilities.md) |
| **State** | Compliant |
| **Coverage** | Adequate |
| **Open work** | none |
| **Scenarios** | `SignInNegotiationContractTest`, `SignInNegotiatorTest`, `LoginFragmentTest`, `INTEG020Suite` |

**Given**
- a server that refuses token sign-in (error 41 or 42), such as Nextcloud Music.

**When**
- the user signs in.

**Then**
- over https the app tries the password once and remembers the method;
- over http it sends no password before the user agrees;
- a wrong password (error 40), no answer or another error is never tried again another way.

### BS-000-506: LMS: a decade or genre shows only songs that belong to it

| | |
| --- | --- |
| **Rule** | [007-4](../../architecture/decisions/ADR-007-servers-and-capabilities.md), [007-5](../../architecture/decisions/ADR-007-servers-and-capabilities.md) |
| **State** | Partially compliant |
| **Coverage** | Adequate |
| **Open work** | correction planned; test required first |
| **Scenarios** | `SongRepositoryYearSampleTest`, `INTEG021Suite`, `LMSSpecificSuite`, `SongRepositoryGenreSampleTest`, `CarGenreShuffleLmsTest`, `E2E011Test`, `DecadeAndGenreSongPageTest`, `LmsDecadeAndGenreScreenTest` |

**Given**
- LMS with songs of several years and genres.

**When**
- the user opens or refreshes a decade or a genre.

**Then**
- only songs of those years, or of that genre, are shown and played;
- the list may be shorter than the decade, or empty.

**Limits:** The incomplete list is accepted, not wanted. The device cases (`E2E011Test`) are started by hand: on API 37 with LMS.

### BS-000-507: Gonic counts "now playing" as a play

| | |
| --- | --- |
| **Rule** | [007-4](../../architecture/decisions/ADR-007-servers-and-capabilities.md), [010-2](../../architecture/decisions/ADR-010-playback-ownership.md) |
| **State** | Compliant |
| **Coverage** | Incomplete |
| **Open work** | test planned |
| **Scenarios** | `GonicSpecificSuite`, `Gap: no test that the app treats this server like the others` |

**Given**
- Gonic, with play reports switched on.

**When**
- a song is played.

**Then**
- Gonic gets the same two reports as every other server.

**Limits:** no test that the app treats Gonic like the others. That Gonic counts the listen twice is a known defect of Gonic, accepted for now: BS-010-002.

### BS-000-508: The app does not guess that a library was replaced

| | |
| --- | --- |
| **Rule** | [004-3](../../architecture/decisions/ADR-004-server-and-account-isolation.md) |
| **State** | Compliant |
| **Coverage** | Manual review required |
| **Open work** | test planned |
| **Scenarios** | `Review` |

**Given**
- the library behind a saved address was exchanged on the server.

**When**
- the app reads it.

**Then**
- the app treats it as the same library;
- only the user's edit or deletion of the entry removes saved content as a whole.

### BS-000-602: When Cast ends, the phone goes on with the same song and its own queue

| | |
| --- | --- |
| **Rule** | Decided by the maintainer on 2026-12-23 |
| **State** | Compliant |
| **Coverage** | Incomplete |
| **Open work** | test planned |
| **Scenarios** | `CastPartialQueueHandBackTest`, `CastSavedQueueReturnTest`, `QueueEditOnAnotherQueueTest`, `Gap: which entries a real receiver describes is unknown (RC-04)` |

**Given**
- the Cast device described only part of its queue.

**When**
- casting ends.

**Then**
- the current song and its position stay;
- if that song is verified and in the phone's saved queue, that queue returns around it;
- if the current song is unknown, or belongs to another account, playback stands still and no other song starts by itself;
- a queue changed meanwhile is not overwritten: the saved queue is only read;
- when the queue shown and the queue playing differ, removing or moving acts only on the song the user sees.

### BS-000-603: The connection for songs keeps seeking, resuming, caching and time limits

| | |
| --- | --- |
| **Rule** | Decided by the maintainer on 2026-12-24 |
| **State** | Compliant |
| **Coverage** | Adequate |
| **Open work** | none |
| **Scenarios** | `MediaHttpPathTest`, `StreamingCacheChainTest`, `StallDetectingDataSourceTest`, `E2E013Test`, `E2E018Test` |

**Given**
- a song plays from the server, or a download was interrupted.

**When**
- the user seeks, the connection stalls, breaks or falls silent, or the user moves on.

**Then**
- playback goes on from the place asked for, and only what is missing is loaded;
- an interrupted download goes on from what it has;
- a silent server ends the request after a few seconds, once and without a hidden repeat;
- moving on ends a waiting request at once.

**Limits:** Cookies are not kept on this path (a known difference). A cut-off is tested once. A server may ignore range requests: loading then starts again from the beginning. Some songs cannot be sought.

### BS-000-605: Internet radio may follow any redirect, without Cithara's data

| | |
| --- | --- |
| **Rule** | Decided by the maintainer on 2026-12-24 |
| **State** | Compliant |
| **Coverage** | Incomplete |
| **Open work** | test planned |
| **Scenarios** | `MediaResponseGuardTest`, `Gap: only that radio does not pass the check for error answers is shown` |

**Given**
- a station's address carries no sign-in data of Cithara.

**When**
- the station redirects, also from https to http.

**Then**
- the station plays;
- nothing of a music server is sent to it: BS-004-016.

**Limits:** Radio does not use OkHttp.

### BS-000-606: An unfinished download is never shown or played as downloaded

| | |
| --- | --- |
| **Rule** | Decided by the maintainer on 2026-12-29 and 2026-12-30 |
| **State** | Partially compliant |
| **Coverage** | Incomplete |
| **Open work** | correction planned |
| **Scenarios** | `OfflinePlayabilityTest`, `DownloaderManagerRequestIdTest`, `DownloadSavedQueriesTest`, `DownloadWaitingGroupTest`, `CarSavedLibraryTest`, `Gap: no test opens Downloads with a failed download, in the app's storage or in a folder the user chose` |

**Given**
- a download waits, runs or failed.

**When**
- the user looks at the song or plays it offline.

**Then**
- the song has no "downloaded" mark and is listed as waiting or failed;
- offline it counts as not on the phone;
- A failed download remains visible in Downloads until it succeeds, the user removes it, or an applicable approved rule requires its removal following a definitive response. While a retry is pending or running, show its current state. A notification alone is insufficient. This applies to both app storage and a user-selected folder.

**Limits:** The last point is about what is shown. It changes no rule for completed, missing or forbidden items (BS-011-005, BS-011-006), and it does not decide whether the app repeats a download by itself after Subsonic error 10. Not met today: a failed download into a folder the user chose leaves no entry in Downloads.

### BS-000-607: A downloaded episode is found again and plays offline

| | |
| --- | --- |
| **Rule** | [011-3](../../architecture/decisions/ADR-011-downloads.md), [011-4](../../architecture/decisions/ADR-011-downloads.md). Decided by the maintainer on 2026-12-14 |
| **State** | Partially compliant |
| **Coverage** | Adequate |
| **Open work** | correction planned; test required first |
| **Scenarios** | `EpisodeStorageTest`, `SessionMediaItemTypeTest`, `MappingUtilPodcastStreamIdTest`, `E2E016Test`, `DownloadHorizontalAdapterTest`, `INTEG026Suite`, `PodcastEpisodeMenuTest`, `EpisodeDownloadTest#anEpisodeInTheAppsStoragePlaysWithTheServerGone`, `EpisodeDownloadTest#anEpisodeInAChosenFolderPlaysWithTheServerGone` |

**Given**
- the server has the episode ready, or it was downloaded before or after it was put into the queue.

**When**
- the user chooses Download in the episode's menu;
- or plays the downloaded episode without a network, from its channel, Downloads or the queue.

**Then**
- Download saves the episode as a song is saved, and Remove takes its place in the menu;
- the copy on the phone plays;
- the episode is listed under its channel in Downloads, also when the podcast list is no longer known, and can be removed.

**Limits:** songs and episodes together in Downloads and "Shuffle all", and no "Undo" for a mixed queue: BS-011-013.

### BS-000-608: Downloads go only with their server, after a question

| | |
| --- | --- |
| **Rule** | [011-3](../../architecture/decisions/ADR-011-downloads.md). Decided by the maintainer on 2026-12-02 |
| **State** | Compliant |
| **Coverage** | Incomplete |
| **Open work** | test planned |
| **Scenarios** | `ServerPurgeIsolationTest`, `ServerDownloadPurgeTest`, `ServerRepositoryDeleteDownloadsTest`, `E2E015Test`, `Gap: nothing tests that the question is asked` |

**Given**
- a server has downloads.

**When**
- its library is reloaded or purged, or the user deletes the server.

**Then**
- a purge leaves every download;
- before a deletion a question says that downloaded music goes too, also in a folder the user chose; Cancel deletes nothing;
- after it, only that server's downloads are gone, waiting ones included, and its saved library (BS-004-006);
- a switch to another server deletes nothing.

### BS-000-610: What enters "Continue listening", and for how long

| | |
| --- | --- |
| **Rule** | Decided by the maintainer on 2026-12-29 |
| **State** | Not verified |
| **Coverage** | Incomplete |
| **Open work** | verification planned |
| **Scenarios** | `MediaManagerResumePolicyTest`, `ResumePointsCapTest`, `Gap: not every part of the rule is tested` |

**Given**
- a long song or an episode was interrupted.

**When**
- the user opens Home.

**Then**
- the row lists podcasts, audiobooks and songs longer than ten minutes that have a saved position;
- neither the age of the position nor the share already heard keeps an item out or takes it out;
- a finished item leaves the row (BS-010-003).

**Limits:** A finished item leaves the row and its bookmark is deleted (BS-010-003). Today's order is newest first, at most 200 items; the order of the row and the number of items it holds are limits that may change, not part of the rule. This specification supersedes an earlier written rule with other limits.

### BS-000-702: A saved part is shown as a part, never as the whole

| | |
| --- | --- |
| **Rule** | Decided by the maintainer on 2026-12-29 |
| **State** | Compliant |
| **Coverage** | Adequate |
| **Open work** | none |
| **Scenarios** | `SongListPageViewModelTest#offlineAGenreShowsItsDownloadedSongsAsSavedOnly`, `SongListPageViewModelTest#offlineAGenreWithNothingDownloadedKeepsTheOfflineText`, `SongListPageViewModelTest#anOnlineFailureShowsTheDownloadedSongsWithCouldntUpdate`, `SongListPageViewModelTest#theServersAnswerReplacesTheSavedSongs`, `SongListPageViewModelTest#anAnsweredEmptyListIsNoContentNotTheSavedSongs`, `SongListPageViewModelTest#theSavedSongsOfOneListAreNotShownOnAnother`, `SongListPageViewModelTest#aDecadeOfflineShowsTheDownloadedSongsOfItsYears`, `SongListPageViewModelTest#theGenreFilterOfflineShowsTheDownloadedSongsOfAllItsGenres`, `AlbumPageTracksStateTest#offlineWithDownloadedSongsOfAnUnfetchedAlbumShowsThemAsSavedOnly`, `ArtistPageAlbumsSectionTest#anUnavailableArtistWithSavedAlbumsShowsThemAsSavedOnlyOfflineAndOnline`, `CarSavedLibraryTest#aPartialAlbumIsNeverShownAsTheAlbumButItsDownloadsAre` |

**Given**
- the server cannot answer;
- the phone holds only some of the songs or albums of the page.

**When**
- the user opens the page.

**Then**
- the saved part is shown and can be played;
- a line says that this is what is saved on the phone;
- an album that was never loaded completely is not presented as the album: its downloaded songs are shown as saved songs.

**Failure and recovery:** with nothing saved, the offline text of BS-001-004.

**Limits:** which lists are saved only in part is a limit that may change, not a rule.

### BS-000-703: "Your top songs" counts what was played on this phone

| | |
| --- | --- |
| **Rule** | Decided by the maintainer on 2026-12-01 |
| **State** | Compliant |
| **Coverage** | Adequate |
| **Open work** | none |
| **Scenarios** | `TopSongsSectionTest` |

**Given**
- the user has played songs of the server in use.

**When**
- Home is shown, with or without a server.

**Then**
- the ranking comes from the plays saved on this phone for that server;
- it looks the same offline, and never says that something is missing because of the server.

### BS-000-705: A link to a saved item opens without the server

| | |
| --- | --- |
| **Rule** | Decided by the maintainer on 2026-12-14 |
| **State** | Compliant |
| **Coverage** | Adequate |
| **Open work** | none |
| **Scenarios** | `SavedLinkLookupTest` |

**Given**
- the item is saved on the phone for the server in use.

**When**
- the user follows a link to it, and the phone is offline or the server gives no usable answer.

**Then**
- the item opens from what is saved;
- offline, no request is sent.

**Failure and recovery:** the server says that the item is gone: the saved copy is not opened. Nothing saved: "Couldn't open the link".

### BS-000-706: Offline search answers from the phone and says so

| | |
| --- | --- |
| **Rule** | Decided by the maintainer on 2026-12-28 |
| **State** | Compliant |
| **Coverage** | Adequate |
| **Open work** | none |
| **Scenarios** | `SearchSuggestionSourceOfflineTest`, `SearchReconnectTest`, `SavedSearchQueriesTest`, `SearchOfflineTextTest` |

**Given**
- the phone is offline, or the server is not answering.

**When**
- the user searches.

**Then**
- saved albums, artists and playlists and downloaded songs of the server in use are found;
- the screen says that the phone is offline and shows what is saved, or that nothing saved matches; a silent server is named instead;
- no request is sent;
- when the server is back, the last search runs again by itself.

**Failure and recovery:** online, a failed search says so, with Retry.

**Limits:** That only **downloaded** songs are found is today's limit, not a requirement. It stays a limitation that may change, not a rule. "The server is not answering" in the Given means the state "not reachable" of BS-006-004: a check that only runs out of time does not bring the app into it.

### BS-000-709: A waiting radio change says what is wrong

| | |
| --- | --- |
| **Rule** | [003-2](../../architecture/decisions/ADR-003-outcomes-and-answers.md), [003-3](../../architecture/decisions/ADR-003-outcomes-and-answers.md). Decided by the maintainer on 2026-12-17 |
| **State** | Compliant |
| **Coverage** | Adequate |
| **Open work** | none |
| **Scenarios** | `RadioPendingPresentationTest#noQueuedChangeShowsTheAddressAlone`, `RadioPendingPresentationTest#featureNotSupportedSaysNothingWasSentAndOffersKeepForANewStation`, `RadioPendingPresentationTest#insufficientPermissionDistinguishesWhatWasSentFromWhatWasNot`, `RadioPendingPresentationTest#authenticationRequiredHasACardOnlyForANewStation`, `RadioPendingPresentationTest#serverTemporarilyUnavailableIsNotDeliveredYet`, `RadioPendingPresentationTest#pendingSynchronizationHasNoCard`, `RadioPendingPresentationTest#aRefusedStationListSaysNothingWasSentAndOffersKeepForANewStation`, `RadioPendingPresentationTest#refusedAfterSendingKeepsTheServerCard`, `RadioPendingPresentationTest#refusedWithoutAReasonOrWithALocalErrorNeverBlamesTheServer`, `RadioPendingPresentationTest#conflictAndUncertainStayAsTheyWere`, `RadioPendingPresentationTest#aDeletionNeverOffersKeepAndSaysItIsWaitingOnlyWhileItWaits`, `RadioPendingPresentationTest#theSixPresentationsAreDistinctForEveryAction`, `RadioPendingPresentationTest#keepFollowsTheOneSharedRuleForADispatchedNewStation`, `RadioPendingPresentationTest#onlyTheStatesThatNothingCanHaveCreatedOfferKeep` |

**Given**
- the user added, changed or deleted a station, and the server does not have the change yet.

**When**
- the user looks at the station or at the waiting changes.

**Then**
- one of six states is named, each with its own words and actions: not supported, not allowed for this account, sign-in needed, server has a problem, waiting to be sent, refused;
- a change that was never sent is never described as refused by the server.

**Failure and recovery:** on a server **known** not to support radio, nothing is saved, the fields stay, and for a new station the editor points to saving it on the phone. No server is declared so today.

**Limits:** A change whose arrival is not confirmed says "Not confirmed" (ADR-003). Before a deletion of a playlist, a radio station or a podcast is sent, BS-000-406 applies. A station edited on the phone and changed elsewhere: BS-000-408. A suspended deletion (BS-000-406) and a station changed or deleted elsewhere (BS-000-408) are further states of a waiting change; their words are approved before they are built.

### BS-000-710: The radio list cannot be loaded

| | |
| --- | --- |
| **Rule** | [001-1](../../architecture/decisions/ADR-001-offline-first.md), [006-1](../../architecture/decisions/ADR-006-no-circuit-breaker.md) |
| **State** | Compliant |
| **Coverage** | Adequate |
| **Open work** | none |
| **Scenarios** | `RadioTabViewsTest#stationsThatCouldNotBeRefreshedShowTheSavedStationsWithTheCalmNoticeNotAnError`, `RadioTabViewsTest#offlineWithNoStationSaysNotAvailableOffline`, `RadioTabViewsTest#aFailureWithNoStationSavedSaysSoCalmlyNotCouldntUpdateNorNoStationsYet`, `RadioTabViewsTest#noStateOfTheTabEverSaysCouldntUpdate`, `CarSavedLibraryTest#radioAnHttp500ListsTheSavedAndThePhoneStations`, `CarSavedLibraryTest#radioAFailedSubsonicStatusListsTheSavedAndThePhoneStations`, `CarSavedLibraryTest#radioADroppedConnectionListsTheSavedAndThePhoneStations`, `CarSavedLibraryTest#radioANotImplementedAnswerListsTheSavedStationsAndIsAskedAgainNextTime`, `CarSavedLibraryTest#radioRefusedCredentialsStillListTheSavedAndThePhoneStations`, `CarSavedLibraryTest#radioRefusedCredentialsWithNothingSavedAreTheSignInError`, `CarSavedLibraryTest#radioAServerFailureWithNothingSavedIsAnEmptyListNotAnError`, `CarSavedLibraryTest#radioEveryKindOfServerFailureWithNothingSavedIsAnEmptyListNeverAnError`, `CarSavedLibraryTest#radioAServerFailureWithStationsSavedListsThem`, `CarSavedLibraryTest#radioABareHttp401WithNothingSavedIsStillAnError`, `CarSavedLibraryTest#radioEveryBrowseAsksTheServerOnceHoweverManyFailedBefore`, `CarSavedLibraryTest#radioAnUnreachableServerWithNothingSavedIsStillNotAnEmptyList`, `E2E016Test` |

**Given**
- the server gives no usable station list.

**When**
- the user opens the Radio tab, or Radio in the car.

**Then**
- the saved stations and the phone's own are shown, with a calm sentence instead of "Couldn't update";
- nothing is remembered: each visit asks again, once;
- in the car: the saved stations or an empty list, never an error. The empty list applies when the server answers with a failure; an unreachable server is BS-000-725.

**Failure and recovery:** a refused sign-in is still reported as such. A **pull** also shows its message bar (ADR-005, later decision).

### BS-000-711: "Keep on this device" gives exactly one station

| | |
| --- | --- |
| **Rule** | [ADR-003](../../architecture/decisions/ADR-003-outcomes-and-answers.md) design decision. Decided by the maintainer on 2026-12-17 |
| **State** | Compliant |
| **Coverage** | Adequate |
| **Open work** | none |
| **Scenarios** | `RadioKeepOnDeviceTest`, `RadioKeepDispatchedCreateTest` |

**Given**
- "Keep on this device" is offered for a new station.

**When**
- the user taps it, also twice or while a delivery starts.

**Then**
- the station is in the phone's own stations once, with the same name, address and home page;
- the waiting change is gone and nothing more is sent;
- no other station changes.

**Failure and recovery:** if the change can no longer be kept, nothing happens to it.

**Limits:** See also BS-003-015.

### BS-000-713: A refused visibility never travels with another change

| | |
| --- | --- |
| **Rule** | Decided by the maintainer on 2026-12-19 |
| **State** | Compliant |
| **Coverage** | Adequate |
| **Open work** | none |
| **Scenarios** | `PlaylistRefusedRenameTest#aSubsequentRenameBuildsOnTheConfirmedNameAndNeverSendsTheRefusedOne`, `PlaylistRefusedRenameTest#anUnrelatedVisibilityEditNeverSendsTheRefusedName`, `INTEG029Suite#aVisibilityChangeThenAPageLoadThenARenameEndsWithTheLastIntentOnTheServer`, `INTEG029Suite#aRefusedVisibilityChangeIsNeverSentAgainAndTheLocalVisibilityIsRestored`, `PlaylistRenameVisibilityTest`, `AmpacheVisibilityTest`, `PlaylistRepositoryFirstSongRemovalTest#privateZeroIndexReplacementIsQueuedForReviewAndSendsNoWrite`, `PlaylistChangesCardTextTest#anEmptyReplaceOffersOnlyTheServerVersionAndAVisibilityQuestionOffersTheChoice`, `PlaylistRefusedVisibilityTest#aPageLoadAfterTheRefusalKeepsTheServersVisibility`, `PlaylistRefusedVisibilityTest#anExplicitRetryMayResendTheRefusedVisibilityAndShowsItAgain`, `PlaylistVisibilityDeliveryTest#theFirstAttemptOfEveryEditFollowsTheServersPolicy`, `PlaylistVisibilityDeliveryTest#anAddedSongLeavesAPublicAmpachePlaylistPublicAndWaits`, `PlaylistVisibilityDeliveryTest#retryAndApplyMyEditBuildEditsWithoutAChoice`, `PlaylistVisibilityDeliveryTest#threeEditsQueuedOfflineAreSentUnderTheVisibilityFoundThen`, `PlaylistVisibilityDeliveryTest#oneChoiceDeliversTheWholeGroupInOrderInOnePass`, `PlaylistVisibilityDeliveryTest#withoutATypeInTheAnswerNothingThatCouldPublishIsSentWithoutTheChoice`, `PlaylistVisibilityDeliveryTest#aWaitingRenameKeepsItsNameAndAWaitingVisibilityIsNotShown`, `PlaylistPageVisibilityChoiceTest#aWaitingRenameKeepsItsNameAfterARefreshAndAReopening`, `PlaylistPageVisibilityChoiceTest#aWholeListWriteOffersNoPrivateAndAsksBeforeItPublishes`, `PlaylistVisibilityClarificationTest#whereTheVisibilityStaysAChangeElsewhereBetweenTheWritesStaysAndTheSecondEditNeedsNoQuestion`, `INTEG029Suite#aVisibilitySetByAnotherDeviceSurvivesEveryEditOfThePhoneOrTheEditWaits`, `PlaylistStaleServerTypeTest`, `INTEG029Suite#aWrongStoredServerTypeNeverPublishesAPrivatePlaylistAndPrivateIsHonoured`, `PlaylistVisibilityDecisionTest#anUpdateOnAServerThatIsNotEstablishedGoesOutUnaskedOnlyWhereItDoesNotSayPublic`, `PlaylistVisibilityDeliveryTest#anEditOfAPublicPlaylistOnAServerThatIsNotEstablishedAsksAndEitherAnswerIsDelivered`, `PlaylistVisibilityDeliveryTest#aPrivateOrUnstatedPlaylistOnAServerThatIsNotEstablishedIsWrittenWithoutTheVisibility`, `PlaylistVisibilityDeliveryTest#editsSavedTogetherOnAServerThatIsNotEstablishedAskOnceAndAreDeliveredInOrder`, `PlaylistVisibilityDeliveryTest#theRemovalOfTheFirstSongNeverMakesAPublicPlaylistPrivateByItself`, `PlaylistVisibilityClarificationTest#onAServerThatIsNotEstablishedAChangeElsewhereBetweenTheWritesAsksAgain`, `PlaylistVisibilityCardTextTest#theReasonForAServerThatIsNotEstablishedClaimsNothingAboutIt`, `PlaylistSupportedServersTest` |

**Given**
- the server refused to make a playlist private or public, or refused a new name.

**When**
- the user makes another change to the playlist.

**Then**
- only the new change is sent;
- the refused one is never sent again unless the user taps Retry;
- a private playlist does not become public by a rename or by opening its page;
- a rename, a song added or removed, and Retry of another change leave the visibility as it is on the server: a visibility that is out of date, or was refused, is never sent with them;
- where a server cannot keep the visibility safely, nothing is written, the change stays pending and the app says why: a rename, changed songs or a new order; the user can then decide (BS-000-740);
- a rename that waits keeps showing the new name, marked as waiting;
- an edit that waited behind one that sets the visibility leaves it as it is, too, once that one is confirmed (BS-000-740).

**Limits:** The protocol does not say that a write without `public` leaves the visibility as it is. Measured on 2026-12-31: Navidrome, Gonic and LMS keep it with every edit; Nextcloud Music ignores the field; Ampache 8.4.0 makes a playlist private with every update and public with every replacement of its songs. **One exception, for Ampache only,** when its answer names it: a rename, an added song and an ordinary removal are sent after a fresh read that says private. If another device makes the playlist public in that moment, it is private again. **A server that is none of these five, or does not say what it is:** a new order waits for the user, and so does every other edit of a public playlist. An edit of a playlist that is private there, or whose visibility the server does not say, is sent without the visibility: none of the five makes a playlist public that way. If the app knows from an earlier answer that the server is Ampache, an edit waits for the user also when the server does not name itself. The app takes the server's type from the answer it has just read. Only a plain rename trusts the type it knew before: if the server behind the address has become an Ampache since, the rename can make a public playlist private, never a private one public. A rename leaves the visibility untouched: BS-000-405.

### BS-000-716: The same song can be in the queue more than once

| | |
| --- | --- |
| **Rule** | Decided by the maintainer on 2026-12-23 |
| **State** | Partially compliant |
| **Coverage** | Incomplete |
| **Open work** | correction planned |
| **Scenarios** | `SavedQueueRowsTest`, `QueueEditOnAnotherQueueTest#sameListWithARepeatedSong_clearUpcomingKeepsTheEarlierEntry`, `QueueEditOnAnotherQueueTest#sameListWithARepeatedSong_theCurrentEntryIsTheOneThePlayerIsAt`, `QueueEditOnAnotherQueueTest#sameListWithARepeatedSong_removeAndMoveOneEntry`, `QueueEditOnAnotherQueueTest#otherList_removeARow`, `QueueEditOnAnotherQueueTest#otherList_removeTheRowAtThePlayersCurrentIndex`, `QueueEditOnAnotherQueueTest#otherList_move`, `QueueEditOnAnotherQueueTest#otherList_clearUpcomingKeepsTheCurrentSong`, `QueueEditOnAnotherQueueTest#otherList_clearUpcomingTakesNothingFromALongerPlayer`, `QueueEditOnAnotherQueueTest#otherList_shuffleUpcomingKeepsTheCurrentSong`, `QueueEditOnAnotherQueueTest#otherList_aPlayersIndexDeletesNoRow`, `QueueEditOnAnotherQueueTest#aRepeatedSongThatWasNotSaved_removeARow`, `QueueEditOnAnotherQueueTest#aRepeatedSongThatWasNotSaved_aPlayersIndexDeletesNoOtherRow`, `CastSavedQueueReturnTest#aRepeatedSongStandsNextToTheSameNeighbours`, `INTEG029Suite#aSongTwiceInTheQueueIsKeptTwiceByTheServer`, `Gap: adding an album or playlist that holds a queued song is not tested` |

**Given**
- a song is in the queue.

**When**
- the user adds it again, alone or with an album or playlist.

**Then**
- every entry stays, in order;
- removing or moving one entry leaves the others alone;
- the app knows which entry is playing;
- a repeated entry is not a repeated play report.

**Limits:** The plain `savePlayQueue` request cannot tell a server which of two equal entries is playing; a server that declares the OpenSubsonic extension `indexBasedQueue` can be told by position. The requests the app uses name the song by its ID alone. LMS merges repeated songs. What the server gets: BS-000-308.

### BS-000-717: An edit of the queue while paused keeps the place

| | |
| --- | --- |
| **Rule** | Decided by the maintainer on 2026-12-23 |
| **State** | Compliant |
| **Coverage** | Adequate |
| **Open work** | none |
| **Scenarios** | `QueueEditDurabilityTest#aSongAddedWhilePaused_reachesTheServer`, `QueueEditDurabilityTest#aSongAddedNext_standsAfterTheCurrentOne`, `QueueEditDurabilityTest#aRemovedSongIsGoneFromTheServer`, `QueueEditDurabilityTest#aMovedSongKeepsTheSongAndPositionToComeBackTo`, `QueueEditDurabilityTest#theUpcomingSongsShuffledAreSaved`, `QueueEditDurabilityTest#theUpcomingSongsClearedAreGone`, `QueueEditDurabilityTest#aRemovalUndoneIsSavedAgain`, `QueueEditDurabilityTest#theCurrentSongRemoved_theNextOneStartsFromTheBeginning`, `QueueEditDurabilityTest#aServerThatLeavesAPositionOfZeroOut_getsTheNextEditToo`, `QueueEditDurabilityTest#theLastSongRemovedWhileCurrent_theOneBeforeStartsFromTheBeginning`, `QueueEditDurabilityTest#aNewQueueStartsAtItsChosenSongAndPosition`, `QueueEditDurabilityTest#manyEditsInARowAreSentOnce`, `QueueEditDurabilityTest#anEditWhilePlayingIsFollowedByThePositionOfThePlayer`, `QueueEditDurabilityTest#anEditAfterARestartBeforeAnythingPlays_reachesTheServer`, `SavedQueueRowsTest#aMovedOccurrenceTakesItsOwnTimesWithIt`, `SavedQueueRowsTest#removingOneOccurrenceLeavesTheOthersAndTheCurrentOne`, `SavedQueueRowsTest#theCurrentEntryRemovedGivesTheNextThatStays_elseTheOneBefore_fromTheStart`, `SavedQueueRowsTest#aListThatIsNotTheRowsKeepsTheTimesByTheOrderOfTheOccurrences` |

**Given**
- playback is paused in the middle of a song.

**When**
- the user adds, removes, moves or shuffles other songs.

**Then**
- the current song and its position stay, also after a restart.

### BS-000-718: The current song is removed from the queue

| | |
| --- | --- |
| **Rule** | Decided by the maintainer on 2026-12-29 |
| **State** | Compliant |
| **Coverage** | Adequate |
| **Open work** | none |
| **Scenarios** | `QueueEditDurabilityTest#theCurrentSongRemoved_theNextOneStartsFromTheBeginning`, `QueueEditDurabilityTest#theLastSongRemovedWhileCurrent_theOneBeforeStartsFromTheBeginning` |

**Given**
- a song is the current one.

**When**
- the user removes it from the queue.

**Then**
- the next song that stays becomes the current one, from its beginning;
- if there is none after it, the one before.

### BS-000-722: Continue Listening without a server

| | |
| --- | --- |
| **Rule** | [001-1](../../architecture/decisions/ADR-001-offline-first.md), [006-2](../../architecture/decisions/ADR-006-no-circuit-breaker.md) |
| **State** | Compliant |
| **Coverage** | Adequate |
| **Open work** | none |
| **Scenarios** | `BookmarkSynchronizerTest`, `ContinueListeningLiveDataTest` |

**Given**
- positions are saved on the phone.

**When**
- the user opens Home offline.

**Then**
- the saved positions are shown, and no bookmark request is sent;
- positions saved offline reach the server later;
- a pull on Home also refreshes this row.

**Failure and recovery:** a late answer after a change of server changes nothing.

**Limits:** The five minutes between two automatic reads are a mechanism. See also BS-000-610, BS-010-003.

### BS-000-725: The car shows what the phone saved

| | |
| --- | --- |
| **Rule** | [001-1](../../architecture/decisions/ADR-001-offline-first.md). Decided by the maintainer on 2026-12-14 |
| **State** | Compliant |
| **Coverage** | Adequate |
| **Open work** | none |
| **Scenarios** | `CarSavedLibraryTest`, `CarBrowseFallbackTest`, `MediaLibrarySessionCallbackFallbackTest` |

**Given**
- the phone has no network, or the server does not answer.

**When**
- the driver opens a list.

**Then**
- what is saved for the server in use appears, without waiting and without a request;
- a genre holds its downloaded songs, without podcast episodes;
- Radio always holds the stations saved on the phone;
- songs show whether they are on the phone;
- with nothing saved, one row says why and leads to Downloads.

**Failure and recovery:** online, a request that fails shows the saved list, if there is one.

**Limits:** Random songs need the server: accepted. Podcast, folders, mixes, search and voice: BS-000-726 to BS-000-729. "The server is not answering" in the Given means the state "not reachable" of BS-006-004: a check that only runs out of time does not bring the app into it.

### BS-000-726: Podcast in the car, offline

| | |
| --- | --- |
| **Rule** | Decided by the maintainer on 2026-12-15 |
| **State** | Compliant |
| **Coverage** | Adequate |
| **Open work** | none |
| **Scenarios** | `CarSavedLibraryTest#podcastEpisodesAreOnlyTheCompletedEpisodeDownloads`, `CarSavedLibraryTest#podcastEpisodesLeaveOutTheSongs`, `CarSavedLibraryTest#podcastEpisodesAreOfTheGivenServerOnly`, `CarSavedLibraryTest#podcastEpisodesAreNewestFirstThenByTitleWithUndatedLast`, `CarSavedLibraryTest#podcastEpisodesAreEmptyWhenNoneIsDownloaded`, `CarSavedLibraryTest#offlinePodcastIsTheDownloadedEpisodesNewestFirstWithoutARequest`, `CarSavedLibraryTest#offlinePodcastIsCutToTheCount`, `CarSavedLibraryTest#offlinePodcastWithNothingDownloadedIsAnEmptySuccessfulList`, `CarSavedLibraryTest#onlinePodcastIsTheServersListUnchanged`, `CarSavedLibraryTest#onlinePodcastAnExceptionListsTheDownloadedEpisodes`, `CarSavedLibraryTest#onlinePodcastAnHttp500ListsTheDownloadedEpisodes`, `CarSavedLibraryTest#onlinePodcastAFailedSubsonicStatusListsTheDownloadedEpisodes`, `CarSavedLibraryTest#onlinePodcastAFailedAnswerWithNothingDownloadedIsTheErrorNotAnEmptyList`, `CarSavedLibraryTest#podcastAMissingRouteAnswerListsTheDownloadedEpisodesAndIsAskedAgain`, `CarSavedLibraryTest#podcastRefusedCredentialsAreTheSignInErrorWhetherOrNotEpisodesAreDownloaded` |

**Given**
- the phone has no network, or the request for podcasts fails.

**When**
- the driver opens Podcast.

**Then**
- only the downloaded episodes of the server in use are listed, newest first, without songs;
- episodes that are not on the phone are left out, because the car cannot dim a row.

**Failure and recovery:** none downloaded: the row that says why.

### BS-000-727: Folders in the car, offline

| | |
| --- | --- |
| **Rule** | Decided by the maintainer on 2026-12-15 |
| **State** | Partially compliant |
| **Coverage** | Adequate |
| **Open work** | correction planned; test required first |
| **Scenarios** | `MediaLibrarySessionCallbackFallbackTest#offlineAFolderListIsShownWhenTheCacheHoldsIt`, `MediaLibrarySessionCallbackFallbackTest#offlineAFolderCacheMissIsTheMessageRowOfTheCause`, `MediaLibrarySessionCallbackFallbackTest#offlineAFolderRequestThatThrowsIsTheMessageRowOfTheCause`, `MediaLibrarySessionCallbackFallbackTest#offlineAnEmptyFolderListIsTheMessageRowOfTheCause`, `MediaLibrarySessionCallbackFallbackTest#offlineAnErrorOrAnExceptionOfASavedSectionIsTheMessageRowOfTheCause`, `MediaLibrarySessionCallbackFallbackTest#offlineRandomKeepsItsMessageRow`, `MediaLibrarySessionCallbackFallbackTest#onlineAFailedFolderRequestIsStillTheServerMessageRow`, `MediaLibrarySessionCallbackFallbackTest#onlineAnEmptyListStaysAnEmptyList`, `MediaLibrarySessionCallbackFallbackTest#songRowsCarryTheDownloadStatus`, `MediaLibrarySessionCallbackFallbackTest#aFolderSongRowIsMarkedWithTheDownloadStatusAndDirectoriesAreNot`, `CarFoldersOfflineTest` |

**Given**
- the phone has no network, or the server does not answer.

**When**
- the driver opens a folder that was opened before, in the car or on the phone.

**Then**
- its last known content appears, without a request;
- each song shows whether it is on the phone.

**Failure and recovery:** never opened, too old, or not allowed to be kept by the server (Nextcloud Music): the row that says why.

**Limits:** "The server is not answering" in the Given means the state "not reachable" of BS-006-004: a check that only runs out of time does not bring the app into it.

### BS-000-728: A mix that cannot start leaves the music alone

| | |
| --- | --- |
| **Rule** | [009-1](../../architecture/decisions/ADR-009-media-session-and-car-messages.md). Decided by the maintainer on 2026-12-14 |
| **State** | Compliant |
| **Coverage** | Adequate |
| **Open work** | none |
| **Scenarios** | `MediaLibrarySessionCallbackMixTest`, `MixNoticeParityTest` |

**Given**
- music is playing;
- the server cannot be asked.

**When**
- the driver starts a mix.

**Then**
- no request is sent;
- the driver is told that there is no connection, or that the server isn't answering;
- the current music and its queue go on unchanged.

**Failure and recovery:** the same when the request is sent and fails.

### BS-000-729: Search and voice in the car, offline

| | |
| --- | --- |
| **Rule** | Decided by the maintainer on 2026-12-14 |
| **State** | Compliant |
| **Coverage** | Adequate |
| **Open work** | none |
| **Scenarios** | `MediaLibrarySessionCallbackFallbackTest#offlineSearchAnswersWithTheDownloadedMatchesWithoutCallingTheServer`, `MediaLibrarySessionCallbackFallbackTest#searchWithAnUnreachableServerAnswersFromDownloadsToo`, `MediaLibrarySessionCallbackFallbackTest#offlineSearchWithNoDownloadedMatchShowsTheMessageRow`, `MediaLibrarySessionCallbackFallbackTest#anOfflineSearchThatReturnsAnErrorShowsTheStatusTitleNotNoMatch`, `MediaLibrarySessionCallbackFallbackTest#anOfflineSearchThatThrowsShowsTheStatusTitleNotNoMatch`, `MediaLibrarySessionCallbackFallbackTest#offlineSearchWithNoMatchSaysThePhonesSearchTextWithNoNetwork`, `MediaLibrarySessionCallbackFallbackTest#offlineSearchWithNoMatchSaysThePhonesSearchTextWithAnUnreachableServer`, `MediaLibrarySessionCallbackFallbackTest#theMessageRowHeadingFollowsTheStatusTitleOfThePhone`, `MediaLibrarySessionCallbackFallbackTest#voiceOfflinePlaysADownloadedSongWithoutCallingTheServer`, `MediaLibrarySessionCallbackFallbackTest#voiceOfflineWithNoDownloadedMatchTellsTheDriverWhyNothingPlays`, `MediaLibrarySessionCallbackFallbackTest#voiceWithAnUnreachableServerNamesTheServerWhenNothingIsDownloaded` |

**Given**
- the phone is offline, or the server does not answer.

**When**
- the driver searches or asks for music.

**Then**
- only songs that are on the phone are found, so that each result plays;
- no request is sent;
- nothing found: the sentence of the phone's search.

**Limits:** "The server is not answering" in the Given means the state "not reachable" of BS-006-004: a check that only runs out of time does not bring the app into it.

### BS-000-730: A heart that could not be saved is told in the car

| | |
| --- | --- |
| **Rule** | [009-1](../../architecture/decisions/ADR-009-media-session-and-car-messages.md). Decided by the maintainer on 2026-12-15 |
| **State** | Compliant |
| **Coverage** | Adequate |
| **Open work** | none |
| **Scenarios** | `BaseSessionCallbackTest#aHeartThatCannotBeSaved_tellsTheRequestingControllerOnly`, `BaseSessionCallbackTest#aHeartThatCannotBeSaved_forAPlatformController_goesToTheNotificationControllerOnce`, `NoticeRoutingBehaviourTest` |

**Given**
- a song plays.

**When**
- the driver taps the heart, and the phone cannot save it.

**Then**
- one message says so, with the phone's words;
- playback goes on.

**Limits:** a heart saved for later gives no message in the car: the button shows it.

### BS-000-731: The sign-in screen in the car goes away by itself

| | |
| --- | --- |
| **Rule** | [009-2](../../architecture/decisions/ADR-009-media-session-and-car-messages.md) |
| **State** | Not verified |
| **Coverage** | Ineffective |
| **Open work** | verification planned |
| **Scenarios** | `LeftSignInNeededTest`, `SignInRecoverySourceTest`, `Gap: the message that disappears in the car is not tested end to end` |

**Given**
- the car says that the user must sign in on the phone.

**When**
- the server accepts the sign-in again, or another server is chosen.

**Then**
- the message disappears and the lists load, without reconnecting the phone.

### BS-000-733: A saved server can be opened without a connection

| | |
| --- | --- |
| **Rule** | [001-1](../../architecture/decisions/ADR-001-offline-first.md) |
| **State** | Compliant |
| **Coverage** | Adequate |
| **Open work** | none |
| **Scenarios** | `OfflineEntryRuleTest`, `ServerListOfflineEntryTest` |

**Given**
- the server's sign-in and its library are saved on the phone.

**When**
- the user chooses the server, and it cannot be reached.

**Then**
- "Open offline" is offered, and opens the saved library and the downloads;
- the sign-in is checked later, with the first answer of the server.

**Failure and recovery:** a wrong password, a certificate problem or a wrong address: not offered, because opening offline would hide the cause. Refused later: "Sign in needed".

### BS-000-734: Changing to another server signs out, after a question

| | |
| --- | --- |
| **Rule** | [004-1](../../architecture/decisions/ADR-004-server-and-account-isolation.md), [004-3](../../architecture/decisions/ADR-004-server-and-account-isolation.md) |
| **State** | Compliant |
| **Coverage** | Adequate |
| **Open work** | none |
| **Scenarios** | `SignOutConfirmationTest`, `OfflineDetailsSheetTest#withANetworkAClickAsksBeforeSigningOut` |

**Given**
- the user is signed in to a server.

**When**
- they choose to change to another server.

**Then**
- if the phone is offline or changes are unsent, the app asks first, and says how many changes wait;
- after the confirmation the user is signed out;
- unsent changes stay and go out after the next sign-in to that server.

**Failure and recovery:** Cancel changes nothing. Online with nothing unsent there is no question.

**Limits:** See also BS-010-010.

### BS-000-735: "Sign in needed" and "server problem" are not "offline"

| | |
| --- | --- |
| **Rule** | [001-3](../../architecture/decisions/ADR-001-offline-first.md), [003-3](../../architecture/decisions/ADR-003-outcomes-and-answers.md) |
| **State** | Not verified |
| **Coverage** | Incomplete |
| **Open work** | verification planned |
| **Scenarios** | `OfflineDetailsSheetTest#signInNeededSaysSoAndOffersSignInAgain`, `OfflineDetailsSheetTest#aRedirectingAddressNamesTheOriginAndEditServerOpensTheForm`, `OfflineDetailsSheetTest#aRedirectingAddressHasNoTryAgain`, `Gap: that nothing is blocked is not tested` |

**Given**
- the server refuses the saved sign-in, or answers with an error.

**When**
- the user goes on using the app.

**Then**
- the state is named, with the way out ("Sign in again", "Edit server");
- nothing is blocked because of it: what is saved can be used and changed.

### BS-000-737: Every text exists in every language

| | |
| --- | --- |
| **Rule** | [009-1](../../architecture/decisions/ADR-009-media-session-and-car-messages.md) |
| **State** | Compliant |
| **Coverage** | Adequate |
| **Open work** | none |
| **Scenarios** | `TranslationCompletenessTest`, `ChangedMeaningTranslationsTest`, `CarMessageTextsTest` |

**Given**
- a text is added, or its meaning changes.

**When**
- the app is built.

**Then**
- every supported language has it, with the same meaning;
- a translation never says more than the app knows.

**Limits:** a test finds a missing text, not a wrong meaning: that needs a reader. Basque and Azerbaijani were not read by a speaker.

### BS-000-738: The trial of the Play edition

| | |
| --- | --- |
| **Rule** | Decided by the maintainer on 2026-12-29 |
| **State** | Compliant |
| **Coverage** | Adequate |
| **Open work** | none |
| **Scenarios** | `AppAccessTest`, `PlayUnlockTest`, `PlayTrialStatusTest` |

**Given**
- seven days have passed since the installation, without a purchase.

**When**
- the user or the car starts music, or a download.

**Then**
- playback and new downloads are locked, and the purchase is offered;
- library, settings, backups and sign-out stay usable.

**Failure and recovery:** a confirmed purchase is remembered on the phone, so it also counts without a connection. Full and Libre have no trial.

### BS-000-739: Backups of the predecessor can be imported

| | |
| --- | --- |
| **Rule** | Decided by the maintainer on 2026-12-29 |
| **State** | Compliant |
| **Coverage** | Adequate |
| **Open work** | none |
| **Scenarios** | `SettingsBackupTest#importsBackupsMadeInThePredecessorFormat`, `SettingsBackupTest#aPredecessorFormatFileImportsAsBeforeWithNoServers`, `ImageSizeSettingsTest#anOldBackupInThePredecessorFormatIsReadTheSameWay`, `AssetLinkSchemeTest#predecessorLinksAreNotOpenedOrParsed` |

**Given**
- the user has a backup file of the app Cithara comes from.

**When**
- they import it.

**Then**
- the settings in the file are taken over, for example "only on Wi-Fi" and the image size;
- links of the predecessor are not opened;
- an Android Auto tab with a value out of range gets its default, and no servers are taken from the file.

**Failure and recovery:** only a deliberate release that breaks compatibility may remove this.

### BS-000-740: The user decides about edits that would set the visibility

| | |
| --- | --- |
| **Rule** | Decided by the maintainer on 2026-12-31; clarified the same day: which edits need another confirmation, and when "private" counts as done |
| **State** | Compliant |
| **Coverage** | Adequate |
| **Open work** | none |
| **Scenarios** | `PlaylistVisibilityCardTextTest#everyReasonShownValueAndCountHasItsOwnText`, `PlaylistVisibilityCardTextTest#theThreeChoicesInTheirOrder`, `PlaylistVisibilityCardTextTest#withoutMakePrivateThereAreTwo`, `PlaylistPageVisibilityChoiceTest#aPublicPlaylistIsOfferedBothAndNeitherNeedsAConfirmation`, `PlaylistPageVisibilityChoiceTest#anUnknownVisibilityIsMadePublicOnlyAfterTheConfirmation`, `PlaylistPageVisibilityChoiceTest#cancelAndBackStoreNothing`, `PlaylistPageVisibilityChoiceTest#aWholeListWriteOffersNoPrivateAndAsksBeforeItPublishes`, `PlaylistPageVisibilityChoiceTest#useServerVersionDiscardsAsBefore`, `PlaylistEditMayAskTest`, `PlaylistVisibilityDeliveryTest#aGroupThatReplacesTheListIsNeverMadePrivateAndPublishesOnlyAfterTheChoice`, `PlaylistVisibilityDeliveryTest#oneChoiceDeliversTheWholeGroupInOrderInOnePass`, `PlaylistVisibilityDeliveryTest#anEditAddedAfterTheCardWasShownIsNotCoveredAndTheChoiceIsNotStored`, `PlaylistVisibilityDeliveryTest#aRefusedEditLosesItsChoiceAndRetryAsksAgain`, `PlaylistVisibilityDeliveryTest#anAnswerThatLeavesTheOutcomeOpenEndsTheChoice`, `PlaylistVisibilityDeliveryTest#aChangeElsewhereAsksAgainAndNothingIsWrittenAfterIt`, `PlaylistVisibilityDeliveryTest#theAppsOwnWriteIsNotTakenForAChangeElsewhere`, `PlaylistVisibilityDeliveryTest#aReadThatFailsOrNeedsASignInWritesNothingAndKeepsTheChoice`, `PlaylistVisibilityDeliveryTest#aReadThatTimesOutWritesNothingAndIsTriedAgain`, `PlaylistVisibilityClarificationTest#whereTheVisibilityStaysAChangeElsewhereBetweenTheWritesStaysAndTheSecondEditNeedsNoQuestion`, `PlaylistVisibilityClarificationTest#whereTheVisibilityDoesNotStayAChangeElsewhereBetweenTheWritesAsksAgain`, `PlaylistVisibilityClarificationTest#nothingBehindAnEditWithAnUnknownOutcomeIsSentUntilAReadConfirmsIt`, `PlaylistVisibilityClarificationTest#onAmpacheNothingBehindAnUnknownOutcomeIsSentAndTheChoiceHoldsAfterTheConfirmation`, `PlaylistVisibilityClarificationTest#anAdditionWithAnUnknownOutcomeKeepsEverythingBehindIt`, `INTEG029Suite#theChoiceForEditsSavedTogetherIsAppliedInOrderAndNothingWaits`, `INTEG029Suite#aVisibilityChangedBeforeOrBetweenTheWritesOfThePhoneIsNotOverwritten`, `PlaylistPrivateProofTest`, `PlaylistStaleServerTypeTest`, `INTEG029Suite#aWrongStoredServerTypeNeverPublishesAPrivatePlaylistAndPrivateIsHonoured`, `PlaylistPublishConfirmationLayoutTest`, `PlaylistPublishConfirmationNameTest`, `PlaylistVisibilityConsentTest` |

**Given**
- edits of a playlist wait because the server sets the visibility with them, may do so, or because they would give the playlist another visibility than the server has now, which the phone did not know.

**When**
- the user opens the playlist.

**Then**
- the app says whether the playlist was public on the server when it last checked, why the edits wait, how many the choice covers, that other users may see a public playlist, and that **Use server version** discards the edits;
- it offers **Apply and make private**, **Apply and make public** and **Use server version**; if the whole song list has to be written again on a server that can make the playlist public with it, **Apply and make private** is not offered;
- before a playlist that is private, or not known to be public, becomes public, the user confirms it once more;
- until the choice nothing is sent; the edits may stay waiting, and are never shown as done;
- one choice counts for the edits shown with it, and for nothing else: not for later edits, a refused edit or one whose outcome is unknown;
- if the visibility on the server is no longer the one shown, except through the app's own confirmed writes for this choice, an edit that may change the visibility is not written and the app asks again;
- a later edit that is guaranteed to leave the visibility as it is (on Navidrome, Gonic, LMS and Nextcloud Music: one that names none) is sent without another question, once the edit before it that sets the visibility is confirmed; a change by another device in between stays. On Ampache, and on a server whose behaviour is not established, the app asks again;
- an edit whose outcome is unknown never counts as confirmed: nothing behind it is sent;
- **Apply and make private** counts as done only when a read after the write shows the playlist as private; if it is still public, the app asks again; if that cannot be read, the change is shown as not confirmed. The name or the songs that have arrived are not sent again;
- a read that fails sends nothing.

**Limits:** A change between the app's last read and its write can escape the comparison. If the app ends while it reads, before a rename is sent, the rename can be shown as not confirmed; the user sends it again. If no answer since the question has stated the playlist's visibility, a change made elsewhere after the choice cannot be seen: edits applied as public can make the playlist public again. None of the five supported servers, as measured, is concerned. Accepted by the maintainer on 2026-12-31, only for the edits shown with the question and after the user has chosen and confirmed **Apply and make public**: no later edit inherits the choice, and **Apply and make private** still counts as done only when a read shows it.

### BS-000-741: An incomplete sign-in

| | |
| --- | --- |
| **Rule** | Decided by the maintainer on 2026-12-31 |
| **State** | Compliant |
| **Coverage** | Adequate |
| **Open work** | none |
| **Scenarios** | `IncompleteSignInStartTest#aPasswordAloneShowsTheSignInScreen`, `IncompleteSignInStartTest#aTokenAloneShowsTheSignInScreen`, `IncompleteSignInStartTest#aSignInWithoutItsUserNameShowsTheSignInScreen`, `IncompleteSignInStartTest#aSignInWithoutItsServerAddressShowsTheSignInScreen`, `IncompleteSignInStartTest#whatWasSavedStaysAndTheUserCanSignInAgain`, `IncompleteSignInAtProcessStartTest`, `RefusedSignInStoredStatesTest`, `IncompleteSignInRepairTest` |

**Given**
- the phone holds a password or token, but no user name or no server address, for example because the app was ended while a sign-in was being cleared.

**When**
- the app starts.

**Then**
- the sign-in screen is shown;
- saved servers, libraries, downloads, waiting changes and settings are unchanged;
- the user can sign in to a saved server again.
