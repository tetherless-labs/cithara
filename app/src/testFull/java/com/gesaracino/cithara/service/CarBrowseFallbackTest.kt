package com.gesaracino.cithara.service

import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.session.LibraryResult
import androidx.media3.session.SessionError
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.service.CarBrowseFallback.Verdict
import com.gesaracino.cithara.util.ConstantsAA
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.MoreExecutors
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CarBrowseFallbackTest {
    private var rechecks = 0
    private var now = 1_000_000L

    private fun fallback(signedIn: Boolean = true, connected: Boolean = true, unreachable: Boolean = false) = CarBrowseFallback(
        CarBrowseInputs(
            isSignedIn = { signedIn },
            isDeviceConnected = { connected },
            serverName = { null },
            openAppIntent = { error("not used by the decision") },
            executor = MoreExecutors.directExecutor(),
            isServerUnreachable = { unreachable },
            recheckServer = { rechecks++ },
        ),
        { now },
    )

    @Test
    fun theRecheckProbeHasAThirtySecondFloor() {
        val unreachable = fallback(unreachable = true)

        unreachable.beforeRequest(needsServer = true)
        now += 5_000
        unreachable.beforeRequest(needsServer = true, savedServes = true)
        assertEquals("a second verdict 5 s later sends no probe", 1, rechecks)

        now += 26_000 // 31 s after the first
        unreachable.beforeRequest(needsServer = true)
        assertEquals(2, rechecks)
    }

    private fun success(vararg items: MediaItem): LibraryResult<ImmutableList<MediaItem>> =
        LibraryResult.ofItemList(ImmutableList.copyOf(items), null)

    private fun error(code: Int): LibraryResult<ImmutableList<MediaItem>> =
        LibraryResult.ofError(SessionError(code, "failed"))

    @Test
    fun signedOutAlwaysShowsTheSignInScreenBeforeAsking() {
        val signedOut = fallback(signedIn = false)

        assertEquals(Verdict.SIGN_IN, signedOut.beforeRequest(needsServer = true))
        assertEquals(Verdict.SIGN_IN, signedOut.beforeRequest(needsServer = false))
    }

    @Test
    fun signedOutBeatsNoNetwork() {
        assertEquals(Verdict.SIGN_IN, fallback(signedIn = false, connected = false).beforeRequest(needsServer = true))
    }

    @Test
    fun noNetworkShortCircuitsOnlyWhatNeedsTheServer() {
        val offline = fallback(connected = false)

        assertEquals(Verdict.NO_NETWORK, offline.beforeRequest(needsServer = true))
        assertEquals(Verdict.PROCEED, offline.beforeRequest(needsServer = false))
    }

    @Test
    fun withANetworkTheRequestIsAlwaysTried() {
        // a server that is not answering is only known from a failed request, so nothing is decided up front
        assertEquals(Verdict.PROCEED, fallback().beforeRequest(needsServer = true))
        assertEquals(Verdict.PROCEED, fallback().beforeRequest(needsServer = false))
    }

    @Test
    fun anUnreachableServerIsAnsweredAtOnceWithoutARequest() {
        val unreachable = fallback(unreachable = true)

        assertEquals(Verdict.SERVER_FAILED, unreachable.beforeRequest(needsServer = true))
        // what is local never waits for the server
        assertEquals(Verdict.PROCEED, unreachable.beforeRequest(needsServer = false))
    }

    @Test
    fun anUnreachableServerIsCheckedOnceInTheBackgroundSoTheMarkCanLift() {
        fallback(unreachable = true).beforeRequest(needsServer = true)

        assertEquals(1, rechecks)
        fallback(unreachable = false).beforeRequest(needsServer = true)
        assertEquals("a reachable server is not probed", 1, rechecks)
    }

    @Test
    fun whatIsSavedGoesOnToTheSavedLibraryWhenTheServerIsUnreachableOrThereIsNoNetwork() {
        assertEquals(Verdict.SAVED_LIBRARY, fallback(unreachable = true).beforeRequest(needsServer = true, savedServes = true))
        assertEquals(Verdict.SAVED_LIBRARY, fallback(connected = false).beforeRequest(needsServer = true, savedServes = true))
        // online, nothing changes: the server is asked
        assertEquals(Verdict.PROCEED, fallback().beforeRequest(needsServer = true, savedServes = true))
    }

    @Test
    fun noNetworkIsTheCauseWhenBothAreTrue() {
        val both = fallback(connected = false, unreachable = true)

        assertEquals(Verdict.NO_NETWORK, both.beforeRequest(needsServer = true))
        assertEquals(Verdict.SAVED_LIBRARY, both.beforeRequest(needsServer = true, savedServes = true))
        assertEquals(Verdict.NO_NETWORK, both.whenSavedIsEmpty())
        assertEquals(Verdict.SERVER_FAILED, fallback(unreachable = true).whenSavedIsEmpty())
    }

    @Test
    fun signedOutBeatsAnUnreachableServer() {
        assertEquals(Verdict.SIGN_IN, fallback(signedIn = false, unreachable = true).beforeRequest(needsServer = true, savedServes = true))
        assertEquals(0, rechecks)
    }

    @Test
    fun theCataloguesPlaylistsAndStarredListsAreServedFromWhatIsSaved() {
        val saved = listOf(
            ConstantsAA.ALBUMS_ID,
            ConstantsAA.ARTISTS_ID,
            ConstantsAA.ARTISTS_BY_ALBUMS_ID,
            ConstantsAA.PLAYLIST_ID,
            ConstantsAA.STARRED_TRACKS_ID,
            ConstantsAA.STARRED_ALBUMS_ID,
            ConstantsAA.STARRED_ARTISTS_ID,
            ConstantsAA.ALBUM_ID + "al1",
            ConstantsAA.ARTIST_ID + "ar1",
            ConstantsAA.PLAYLIST_ID + "pl1",
            ConstantsAA.LAST_PLAYED_ID,
            ConstantsAA.MOST_PLAYED_ID,
            ConstantsAA.RECENTLY_ADDED_ID,
            ConstantsAA.GENRES_ID,
            ConstantsAA.GENRES_ID + "Jazz",
            ConstantsAA.RADIO_ID,
            ConstantsAA.PODCAST_ID,
        )
        for (id in saved) assertTrue(id, CarBrowseFallback.servesSaved(id))
        val notSaved = listOf(
            ConstantsAA.RANDOM_ID,
            ConstantsAA.QUICKMIX_ID,
            ConstantsAA.MYMIX_ID,
            ConstantsAA.DISCOVERYMIX_ID,
        )
        for (id in notSaved) assertFalse(id, CarBrowseFallback.servesSaved(id))
    }

    @Test
    fun theFolderLevelsAreLetThroughForThePhonesHttpCacheButRandomIsNot() {
        val folders = listOf(
            ConstantsAA.FOLDER_ID,
            ConstantsAA.FOLDER_ID + "f1",
            ConstantsAA.INDEX_ID + "x",
            ConstantsAA.DIRECTORY_ID + "x",
        )
        for (id in folders) assertTrue(id, CarBrowseFallback.servesSaved(id))
        assertFalse(CarBrowseFallback.servesSaved(ConstantsAA.RANDOM_ID))
    }

    @Test
    fun noNetworkAndAnUnreachableServerLetTheFoldersThroughButNotRandom() {
        for (id in listOf(ConstantsAA.FOLDER_ID, ConstantsAA.FOLDER_ID + "f1", ConstantsAA.INDEX_ID + "x", ConstantsAA.DIRECTORY_ID + "x")) {
            assertEquals(id, Verdict.SAVED_LIBRARY, fallback(connected = false).beforeRequest(CarBrowseFallback.needsServer(id), CarBrowseFallback.servesSaved(id)))
            assertEquals(id, Verdict.SAVED_LIBRARY, fallback(unreachable = true).beforeRequest(CarBrowseFallback.needsServer(id), CarBrowseFallback.servesSaved(id)))
            // online nothing changes
            assertEquals(id, Verdict.PROCEED, fallback().beforeRequest(CarBrowseFallback.needsServer(id), CarBrowseFallback.servesSaved(id)))
        }
        val random = ConstantsAA.RANDOM_ID
        assertEquals(Verdict.NO_NETWORK, fallback(connected = false).beforeRequest(CarBrowseFallback.needsServer(random), CarBrowseFallback.servesSaved(random)))
        assertEquals(Verdict.SERVER_FAILED, fallback(unreachable = true).beforeRequest(CarBrowseFallback.needsServer(random), CarBrowseFallback.servesSaved(random)))
    }

    private val homeGenresAndRadio = listOf(
        ConstantsAA.LAST_PLAYED_ID,
        ConstantsAA.MOST_PLAYED_ID,
        ConstantsAA.RECENTLY_ADDED_ID,
        ConstantsAA.GENRES_ID,
        ConstantsAA.GENRES_ID + "Jazz",
        ConstantsAA.RADIO_ID,
        ConstantsAA.PODCAST_ID,
    )

    @Test
    fun noNetworkGoesOnToTheSavedLibraryForTheHomeListsGenresAndRadio() {
        val offline = fallback(connected = false)
        for (id in homeGenresAndRadio) {
            assertEquals(id, Verdict.SAVED_LIBRARY, offline.beforeRequest(CarBrowseFallback.needsServer(id), CarBrowseFallback.servesSaved(id)))
        }
        for (id in listOf(ConstantsAA.RANDOM_ID)) {
            assertEquals(id, Verdict.NO_NETWORK, offline.beforeRequest(CarBrowseFallback.needsServer(id), CarBrowseFallback.servesSaved(id)))
        }
    }

    @Test
    fun anUnreachableServerGoesOnToTheSavedLibraryForTheHomeListsGenresAndRadio() {
        val unreachable = fallback(unreachable = true)
        for (id in homeGenresAndRadio) {
            assertEquals(id, Verdict.SAVED_LIBRARY, unreachable.beforeRequest(CarBrowseFallback.needsServer(id), CarBrowseFallback.servesSaved(id)))
        }
        for (id in listOf(ConstantsAA.RANDOM_ID)) {
            assertEquals(id, Verdict.SERVER_FAILED, unreachable.beforeRequest(CarBrowseFallback.needsServer(id), CarBrowseFallback.servesSaved(id)))
        }
    }

    @Test
    fun staticDownloadsAndHistoryIdsDoNotNeedTheServer() {
        val local = listOf(
            ConstantsAA.ROOT_ID,
            ConstantsAA.HOME_ID,
            ConstantsAA.MADE_FOR_YOU_ID,
            ConstantsAA.STARRED_BUNDLE_ID,
            ConstantsAA.TRACKS_ID,
            ConstantsAA.DOWNLOADED_ID,
            ConstantsAA.RECENT_TRACKS_ID,
        )
        for (id in local) assertFalse(id, CarBrowseFallback.needsServer(id))
    }

    @Test
    fun everyOtherIdNeedsTheServer() {
        val remote = listOf(
            ConstantsAA.ALBUMS_ID,
            ConstantsAA.ARTISTS_ID,
            ConstantsAA.PLAYLIST_ID,
            ConstantsAA.PODCAST_ID,
            ConstantsAA.RADIO_ID,
            ConstantsAA.STARRED_TRACKS_ID,
            ConstantsAA.RANDOM_ID,
            ConstantsAA.GENRES_ID,
            ConstantsAA.ALBUM_ID + "al1",
            ConstantsAA.ARTIST_ID + "ar1",
            ConstantsAA.PLAYLIST_ID + "pl1",
            ConstantsAA.FOLDER_ID + "f1",
        )
        for (id in remote) assertTrue(id, CarBrowseFallback.needsServer(id))
    }

    @Test
    fun anAnswerWithItemsOrNothingIsKept() {
        val answer = fallback()

        assertEquals(Verdict.PROCEED, answer.afterResult(true, success()))
        val song = MediaItem.Builder()
            .setMediaId("s1")
            .setMediaMetadata(MediaMetadata.Builder().setIsBrowsable(false).setIsPlayable(true).build())
            .build()
        assertEquals(Verdict.PROCEED, answer.afterResult(true, success(song)))
    }

    @Test
    fun anAuthenticationFailureShowsTheSignInScreen() {
        assertEquals(
            Verdict.SIGN_IN,
            fallback().afterResult(true, error(SessionError.ERROR_SESSION_AUTHENTICATION_EXPIRED))
        )
    }

    @Test
    fun anyOtherFailureShowsTheMessageRow() {
        assertEquals(Verdict.SERVER_FAILED, fallback().afterResult(true, error(SessionError.ERROR_IO)))
        assertEquals(Verdict.SERVER_FAILED, fallback().afterFailure(true))
    }

    @Test
    fun anUnknownIdIsNotAServerFailure() {
        assertEquals(Verdict.PROCEED, fallback().afterResult(true, error(SessionError.ERROR_BAD_VALUE)))
    }

    @Test
    fun aFailureOfWhatIsLocalIsLeftAlone() {
        // the message row opens Downloads: it must not stand in for Downloads itself
        assertEquals(Verdict.PROCEED, fallback().afterResult(false, error(SessionError.ERROR_IO)))
        assertEquals(Verdict.PROCEED, fallback().afterFailure(false))
    }
}
