package com.gesaracino.cithara.viewmodel

import android.app.Application
import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import androidx.lifecycle.LiveData
import androidx.lifecycle.Observer
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import com.gesaracino.cithara.core.network.NetworkGraph
import com.gesaracino.cithara.model.HomeSector
import com.gesaracino.cithara.subsonic.models.AlbumID3
import com.gesaracino.cithara.subsonic.models.ArtistID3
import com.gesaracino.cithara.subsonic.models.Genre
import com.gesaracino.cithara.subsonic.models.Playlist
import com.gesaracino.cithara.testutil.subsonic.SubsonicClientRule
import com.gesaracino.cithara.util.Constants
import com.gesaracino.cithara.util.Preferences
import mockwebserver3.MockWebServer
import okhttp3.ExperimentalOkHttpApi
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import java.util.concurrent.atomic.AtomicInteger

/**
 * Every pull of the app, through its production view model and the production HTTP client (ADR-006 006-2, ADR-005
 * 005-1): the pull's own requests are the attempt. A server marked unreachable is asked for the content at once, with no
 * `ping` before it, also on a network that was never validated (a LAN without internet); without a device network
 * nothing is sent and the pull says so.
 *
 * The screen is wired as its fragment wires it, the reload of a reconnect included: the answer of a pull is itself what
 * makes the app online again, so the requests of those reloads are counted too.
 */
@OptIn(ExperimentalOkHttpApi::class)
@RunWith(ParameterizedRobolectricTestRunner::class)
class PullIsTheAttemptTest(private val case: PullCase) {
    private val mock = MockWebServer()

    @get:Rule
    val subsonic = SubsonicClientRule.forMockServer(mock, serverId = "pull-is-the-attempt-${servers.incrementAndGet()}")

    @get:Rule
    val instantTaskExecutor = InstantTaskExecutorRule()

    private val server by lazy { PullScreensHarness(mock, subsonic) }
    private val application: Application = ApplicationProvider.getApplicationContext()
    private val observed = mutableListOf<Pair<LiveData<Any?>, Observer<Any?>>>()
    private val models = ViewModelStore()

    @Before
    fun setUp() {
        server.setUp()
    }

    @After
    fun tearDown() {
        observed.forEach { (live, observer) -> live.removeObserver(observer) }
        // What the models collect ends with them: it would ask the next test's server.
        models.clear()
        server.tearDown()
    }

    /** A screen's view model as the fragment uses it. */
    class Screen(
        val pull: (ended: (PullResult) -> Unit) -> Unit,
        val onReconnects: (Long) -> Unit,
    )

    class PullCase(
        private val name: String,
        /** The content reads of one pull, each with how often it is asked. */
        val content: Map<String, Int>,
        /**
         * How much more often a read of the loaded screen may be sent, because the pull's own answer ends the offline
         * mode and that reconnect reloads it.
         */
        val againWhenLoaded: Map<String, Int> = emptyMap(),
        /**
         * The same for a screen whose loads had got no answer: the reconnect loads again what had failed. Whether it
         * does depends on whether the pull's request still runs then, so these are upper limits.
         */
        val againWhenOpenedAway: Map<String, Int> = emptyMap(),
        val open: PullIsTheAttemptTest.() -> Screen,
    ) {
        override fun toString() = name
    }

    private fun <T : ViewModel> held(model: T): T {
        val factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <V : ViewModel> create(modelClass: Class<V>): V = model as V
        }
        return ViewModelProvider(models, factory)[model.javaClass]
    }

    private fun <T> watch(live: LiveData<T>) {
        val observer = Observer<Any?> { }
        @Suppress("UNCHECKED_CAST")
        val any = live as LiveData<Any?>
        any.observeForever(observer)
        observed += any to observer
    }

    /** Opens the screen and waits until what its opening asked is answered and at rest. */
    private fun opened(): Screen {
        val screen = case.open(this)
        watch(NetworkGraph.offlineMode.reconnectsLiveData().also { live ->
            val observer = Observer<Long> { screen.onReconnects(it) }
            live.observeForever(observer)
            @Suppress("UNCHECKED_CAST")
            observed += (live as LiveData<Any?>) to (observer as Observer<Any?>)
        })
        server.awaitQuiet()
        return screen
    }

    private fun pulled(screen: Screen): PullResult {
        var result: PullResult? = null
        screen.pull { result = it }
        server.await("the pull ends") { result != null }
        server.awaitQuiet()
        return result!!
    }

    private fun sent(): Map<String, Int> = server.requests().groupingBy { it }.eachCount()

    /** The content reads of the pull, at most [again] more of the reloads, and no other request (so no `ping`). */
    private fun assertContentAskedWithoutAProbe(again: Map<String, Int>, result: PullResult) {
        val sent = sent()
        (case.content.keys + again.keys + sent.keys).forEach { read ->
            val least = case.content[read] ?: 0
            val most = least + (again[read] ?: 0)
            val times = sent[read] ?: 0
            assertTrue("$read sent $times times, expected $least to $most; all: $sent", times in least..most)
        }
        assertEquals("the server answered", PullResult.DONE, result)
    }

    @Test
    fun aPullOfALoadedScreenAsksAServerMarkedUnreachableForItsContent() {
        assertFalse("the control of the network without validated internet", server.networkIsValidated())
        val screen = opened()
        server.markServerUnreachable()
        server.forget()

        val result = pulled(screen)

        assertContentAskedWithoutAProbe(case.againWhenLoaded, result)
    }

    /** The screen's own loads failed: the pull's answer is also what lets the screen load them again. */
    @Test
    fun aPullOfAScreenWhoseLoadsGotNoAnswerAsksTheServerForItsContent() {
        server.serverAnswers = false
        val screen = opened()
        server.markServerUnreachable()
        server.serverAnswers = true
        server.forget()

        val result = pulled(screen)

        assertContentAskedWithoutAProbe(case.againWhenOpenedAway, result)
    }

    @Test
    fun aPullWithoutADeviceNetworkSendsNothingAndSaysSo() {
        server.deviceHasNetwork(false)
        val screen = opened()
        server.forget()

        val result = pulled(screen)

        assertEquals(emptyList<String>(), server.requests())
        assertEquals(PullResult.OFFLINE, result)
    }

    // ---- the screens

    private fun home(): Screen {
        val sectors = listOf(
            Constants.HOME_SECTOR_DISCOVERY, Constants.HOME_SECTOR_CONTINUE_LISTENING, Constants.HOME_SECTOR_FLASHBACK,
            Constants.HOME_SECTOR_MOST_PLAYED, Constants.HOME_SECTOR_LAST_PLAYED, Constants.HOME_SECTOR_RECENTLY_ADDED,
            Constants.HOME_SECTOR_NEW_RELEASES, Constants.HOME_SECTOR_PINNED_PLAYLISTS, Constants.HOME_SECTOR_SHARED,
            Constants.HOME_SECTOR_STARRED_TRACKS,
        ).mapIndexed { index, id -> HomeSector(id, id, true, index) }
        Preferences.setHomeSectorList(sectors)
        val model = held(HomeViewModel(application))
        val owner = server.owner
        watch(model.getDiscoverSongSample(owner)); watch(model.discoverState)
        watch(model.getPinnedPlaylists(owner)); watch(model.pinnedPlaylistsState)
        watch(model.getYearList(owner)); watch(model.flashbackState)
        watch(model.getShares(owner)); watch(model.sharesState)
        watch(model.getStarredTracks(owner)); watch(model.starredTracksState)
        watch(model.continueListening); watch(model.continueListeningState)
        model.syncBookmarks(false, null)
        watch(model.getMostPlayedAlbums(owner)); watch(model.mostPlayedAlbumsState)
        watch(model.getRecentlyPlayedAlbumList(owner)); watch(model.recentlyPlayedAlbumsState)
        watch(model.getMostRecentlyAddedAlbums(owner)); watch(model.recentlyAddedAlbumsState)
        watch(model.getRecentlyReleasedAlbums(owner)); watch(model.newReleasesState)
        return Screen({ ended -> model.refreshAll(owner) { ended(it) } }, { model.onReconnects(owner, it) })
    }

    private fun library(): Screen {
        val model = held(LibraryViewModel(application))
        val owner = server.owner
        watch(model.getMusicFolders(owner)); watch(model.musicFolderState)
        watch(model.getAlbumSample(owner)); watch(model.albumState)
        watch(model.getArtistSample(owner)); watch(model.artistState)
        watch(model.getGenreSample(owner)); watch(model.genreState)
        watch(model.getPlaylistSample(owner)); watch(model.playlistState)
        return Screen({ ended -> model.pull.pullAndReport { ended(it) } }, { model.onReconnects(owner, it) })
    }

    private fun albumCatalogue(): Screen {
        val model = held(AlbumCatalogueViewModel(application))
        watch(model.getState()); watch(model.getUiState()); watch(model.getSwipeRefreshing())
        return Screen({ ended -> model.pull.pullAndReport { ended(it) } }, model::onReconnects)
    }

    private fun artistCatalogue(): Screen {
        val model = held(ArtistCatalogueViewModel(application))
        watch(model.getState()); watch(model.getUiState()); watch(model.getSwipeRefreshing())
        return Screen({ ended -> model.pull.pullAndReport { ended(it) } }, model::onReconnects)
    }

    // The catalogue screens of genres and playlists have no reload of their own: their flows revalidate themselves.
    private fun genreCatalogue(): Screen {
        val model = held(GenreCatalogueViewModel(application))
        watch(model.state); watch(model.genreList)
        return Screen({ ended -> model.pull.pullAndReport { ended(it) } }, model::onReconnects)
    }

    private fun playlistCatalogue(): Screen {
        val model = held(PlaylistCatalogueViewModel(application))
        watch(model.state); watch(model.sortedPlaylistList)
        return Screen({ ended -> model.pull.pullAndReport { ended(it) } }, model::onReconnects)
    }

    private fun albumList(title: String, artist: ArtistID3? = null): Screen {
        val model = held(AlbumListPageViewModel(application))
        model.title = title
        model.artist = artist
        watch(model.albumsSectionState); watch(model.albumList)
        model.openList()
        return Screen({ ended -> model.pull.pullAndReport { ended(it) } }, model::onReconnects)
    }

    private fun starredArtists(): Screen {
        val model = held(ArtistListPageViewModel(application))
        model.title = Constants.ARTIST_STARRED
        watch(model.artistsSectionState); watch(model.artistList)
        model.openList()
        return Screen({ ended -> model.pull.pullAndReport { ended(it) } }, model::onReconnects)
    }

    private fun songList(setUp: SongListPageViewModel.() -> Unit): Screen {
        val model = held(SongListPageViewModel(application))
        model.setUp()
        watch(model.songList); watch(model.songsSectionState)
        model.openList()
        return Screen({ ended -> model.pull.pullAndReport { ended(it) } }, model::onReconnects)
    }

    private fun albumPage(): Screen {
        val model = held(AlbumPageViewModel(application))
        model.setAlbum(server.owner, AlbumID3().apply { id = "al1"; name = "Album"; artistId = "ar1" })
        watch(model.albumSongLiveList); watch(model.tracksSectionState); watch(model.album); watch(model.albumInfo)
        watch(model.pull.spinnerChanges())
        return Screen({ ended -> model.pull.pullAndReport { ended(it) } }, model::onReconnects)
    }

    private fun artistPage(): Screen {
        val model = held(ArtistPageViewModel(application))
        model.artist = ArtistID3().apply { id = "ar1"; name = "Artist" }
        model.fetchCategorizedAlbums(server.owner)
        watch(model.getArtistInfo("ar1")); watch(model.artistTopSongList); watch(model.albumsState)
        watch(model.topSongsState); watch(model.biographyState); watch(model.similarArtistsState); watch(model.pull.spinnerChanges())
        return Screen({ ended -> model.pull.pullAndReport { ended(it) } }, model::onReconnects)
    }

    private fun playlistPage(): Screen {
        val model = held(PlaylistPageViewModel(application))
        model.setPlaylist(Playlist("p1").apply { name = "List"; songCount = 1 })
        watch(model.playlistSongLiveList); watch(model.songsSectionState); watch(model.pull.spinnerChanges())
        return Screen({ ended -> model.pull.pullAndReport { ended(it) } }, model::onReconnects)
    }

    private fun radio(): Screen {
        val model = held(RadioViewModel(application))
        watch(model.state); watch(model.internetRadioStations)
        model.loadInternetRadioStations()
        return Screen({ ended -> model.pull.pullAndReport { ended(it) } }, model::onReconnects)
    }

    private fun podcasts(): Screen {
        val model = held(PodcastViewModel(application))
        watch(model.channelsState); watch(model.newestState); watch(model.podcastChannels); watch(model.newestPodcastEpisodes)
        model.loadPodcasts()
        return Screen({ ended -> model.pull.pullAndReport { ended(it) } }, model::onReconnects)
    }

    companion object {
        /** A server of its own for each test: nothing saved by another one answers for this screen. */
        private val servers = AtomicInteger()

        private fun once(vararg operations: String): Map<String, Int> = operations.associateWith { 1 }

        /** One full read of the album catalogue: its change token, the page and the empty page that ends it. */
        private val catalogueRead = mapOf("getScanStatus" to 1, "getAlbumList2:alphabeticalByName" to 2)

        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
        fun pulls(): List<Array<Any>> = listOf(
            PullCase(
                "Music tab",
                once(
                    "getPlaylists", "getRandomSongs", "getShares", "getStarred2", "getBookmarks",
                    "getAlbumList2:frequent", "getAlbumList2:recent", "getAlbumList2:newest",
                ) + mapOf("getAlbumList2:byYear" to 3),
                againWhenLoaded = once("getBookmarks"),
                // The last two: Flashback, loaded again with no saved album yet, also has the catalogue read.
                againWhenOpenedAway = once("getBookmarks", "getShares") + mapOf("getAlbumList2:byYear" to 2) + catalogueRead,
            ) { home() },
            PullCase(
                "Library tab",
                catalogueRead + once("getArtists", "getGenres", "getPlaylists", "getMusicFolders"),
                againWhenOpenedAway = catalogueRead + once("getArtists", "getMusicFolders"),
            ) { library() },
            PullCase("Albums", catalogueRead) { albumCatalogue() },
            PullCase("Artists", once("getArtists")) { artistCatalogue() },
            PullCase("Genres", once("getGenres")) { genreCatalogue() },
            PullCase("Playlists", once("getPlaylists")) { playlistCatalogue() },
            PullCase("Most played", once("getAlbumList2:frequent"), againWhenOpenedAway = mapOf("getAlbumList2:frequent" to 2)) {
                albumList(Constants.ALBUM_MOST_PLAYED)
            },
            PullCase("Recently played", once("getAlbumList2:recent"), againWhenOpenedAway = mapOf("getAlbumList2:recent" to 2)) {
                albumList(Constants.ALBUM_RECENTLY_PLAYED)
            },
            PullCase("Recently added", once("getAlbumList2:newest"), againWhenOpenedAway = mapOf("getAlbumList2:newest" to 2)) {
                albumList(Constants.ALBUM_RECENTLY_ADDED)
            },
            PullCase("New releases", once("getAlbumList2:byYear"), againWhenOpenedAway = mapOf("getAlbumList2:byYear" to 2)) {
                albumList(Constants.ALBUM_NEW_RELEASES)
            },
            PullCase("Starred albums", once("getStarred2"), againWhenOpenedAway = once("getStarred2")) {
                albumList(Constants.ALBUM_STARRED)
            },
            PullCase("An artist's albums", once("getArtist")) {
                albumList(Constants.ALBUM_FROM_ARTIST, ArtistID3().apply { id = "ar1"; name = "Artist" })
            },
            PullCase("Starred artists", once("getStarred2")) { starredArtists() },
            PullCase("Songs of a genre", once("getRandomSongs")) {
                songList { title = Constants.MEDIA_BY_GENRE; genre = Genre().apply { genre = "Rock" } }
            },
            PullCase("Songs of several genres", once("getSongsByGenre")) {
                songList { title = Constants.MEDIA_BY_GENRES; filters.add("Rock"); filterNames.add("Rock") }
            },
            PullCase("Songs of a decade", once("getRandomSongs")) {
                songList { title = Constants.MEDIA_BY_YEAR; year = 1990 }
            },
            PullCase("Top songs of an artist", once("getTopSongs")) {
                songList { title = Constants.MEDIA_BY_ARTIST; artist = ArtistID3().apply { id = "ar1"; name = "Artist" } }
            },
            PullCase("Starred songs", once("getStarred2")) { songList { title = Constants.MEDIA_STARRED } },
            PullCase("Album page", once("getAlbum", "getAlbumInfo2")) { albumPage() },
            PullCase(
                "Artist page",
                once("getArtist", "getTopSongs", "getArtistInfo2"),
                againWhenOpenedAway = once("getTopSongs", "getArtistInfo2"),
            ) { artistPage() },
            PullCase("Playlist page", once("getPlaylist")) { playlistPage() },
            PullCase("Radio", once("getInternetRadioStations"), againWhenOpenedAway = once("getInternetRadioStations")) {
                radio()
            },
            PullCase(
                "Podcasts",
                once("getPodcasts", "getNewestPodcasts"),
                againWhenOpenedAway = once("getPodcasts", "getNewestPodcasts"),
            ) { podcasts() },
        ).map { arrayOf(it as Any) }
    }
}
