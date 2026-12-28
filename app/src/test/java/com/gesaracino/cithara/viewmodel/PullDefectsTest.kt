package com.gesaracino.cithara.viewmodel

import android.app.Application
import android.os.Looper
import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import androidx.lifecycle.LiveData
import androidx.lifecycle.Observer
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.subsonic.models.AlbumID3
import com.gesaracino.cithara.core.network.NetworkGraph
import com.gesaracino.cithara.subsonic.models.MusicFolder
import com.gesaracino.cithara.testutil.subsonic.SubsonicClientRule
import mockwebserver3.MockWebServer
import okhttp3.ExperimentalOkHttpApi
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Defects of the pull to refresh, each through the screen's production view model against a local server: one loading
 * sign, a section's Retry that shows that it works, and the music folders of the Library tab, which
 * a late older answer or an answer without the list never replace.
 */
@OptIn(ExperimentalOkHttpApi::class)
@RunWith(AndroidJUnit4::class)
class PullDefectsTest {
    private val mock = MockWebServer()

    @get:Rule
    val subsonic = SubsonicClientRule.forMockServer(mock, serverId = "pull-defects-${servers.incrementAndGet()}")

    @get:Rule
    val instantTaskExecutor = InstantTaskExecutorRule()

    private val server by lazy { PullScreensHarness(mock, subsonic) }
    private val application: Application = ApplicationProvider.getApplicationContext()
    private val observed = mutableListOf<Pair<LiveData<Any?>, Observer<Any?>>>()
    private val models = ViewModelStore()
    private val latches = mutableListOf<CountDownLatch>()

    @Before
    fun setUp() = server.setUp()

    @After
    fun tearDown() {
        latches.forEach { it.countDown() }
        server.otherwise = { null }
        observed.forEach { (data, observer) -> data.removeObserver(observer) }
        models.clear()
        server.tearDown()
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T> watch(data: LiveData<T>) {
        val observer = Observer<Any?> { }
        (data as LiveData<Any?>).observeForever(observer)
        observed += data to observer
    }

    @Suppress("UNCHECKED_CAST")
    private inline fun <reified T : ViewModel> held(model: T): T = ViewModelProvider(
        models,
        object : ViewModelProvider.Factory {
            override fun <V : ViewModel> create(modelClass: Class<V>): V = model as V
        },
    )[T::class.java]

    private fun hold() = CountDownLatch(1).also { latches += it }

    private fun after(millis: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(millis))

    @Test
    fun aPullOfAnAlbumsScreenWithNothingSavedTurnsNoSecondLoadingSign() {
        val latch = hold()
        server.otherwise = { if (it.startsWith("getAlbumList2")) latch.await(20, TimeUnit.SECONDS).let { null } else null }
        val albums = held(AlbumCatalogueViewModel(application))
        watch(albums.getUiState()); watch(albums.getLoadingStatus()); watch(albums.getSwipeRefreshing())
        albums.loadAlbums()
        server.await("the first load shows its own sign") { albums.getLoadingStatus().value == true }

        albums.pull.pull()
        server.awaitHeld()
        after(400)

        assertEquals("the spinner is the sign", true, albums.getSwipeRefreshing().value)
        assertEquals(false, albums.getLoadingStatus().value)
        after(5_000)
        assertEquals("nor after the spinner", false, albums.getLoadingStatus().value)
    }

    @Test
    fun aPodcastSectionsRetryTurnsTheSpinnerAlsoWithTheServerMarkedUnreachable() {
        server.serverAnswers = false
        val podcasts = held(PodcastViewModel(application))
        watch(podcasts.channelsState); watch(podcasts.podcastChannels); watch(podcasts.pull.state)
        podcasts.loadPodcasts()
        server.awaitQuiet()
        server.markServerUnreachable()
        server.serverAnswers = true
        val latch = hold()
        server.otherwise = { latch.await(20, TimeUnit.SECONDS); null }
        server.forget()

        podcasts.retryChannels()
        server.awaitHeld()

        assertEquals(listOf("getPodcasts"), server.requests())
        assertEquals(true, podcasts.pull.state.value!!.spinner)
    }

    private fun library(): Pair<LibraryViewModel, () -> List<String?>?> {
        val model = held(LibraryViewModel(application))
        var folders: List<MusicFolder>? = null
        val data = model.getMusicFolders(server.owner)
        data.observe(server.owner) { folders = it }
        watch(model.musicFolderState)
        return model to { folders?.map { it.name } }
    }

    private fun folders(name: String) = server.ok(""","musicFolders":{"musicFolder":[{"id":"1","name":"$name"}]}""")

    @Test
    fun theFolderListOfTheOpeningThatComesAfterThePullsDoesNotReplaceIt() {
        val latch = hold()
        val asked = AtomicInteger()
        server.otherwise = { operation ->
            when {
                operation != "getMusicFolders" -> null
                asked.incrementAndGet() == 1 -> {
                    latch.await(20, TimeUnit.SECONDS)
                    folders("old")
                }
                else -> folders("new")
            }
        }
        val (model, shown) = library()
        server.await("the opening asks") { asked.get() == 1 }

        model.refreshAll()
        server.await("the pulled list shows") { shown() == listOf("new") }
        latch.countDown()
        server.awaitQuiet()

        assertEquals(listOf("new"), shown())
    }

    @Test
    fun anOkAnswerWithoutTheFolderListLeavesTheShownFoldersAndIsAFailure() {
        val (model, shown) = library()
        server.await("the folders show") { shown() == listOf("Music") }
        server.awaitQuiet()
        server.otherwise = { if (it == "getMusicFolders") server.ok("") else null }

        model.refreshAll()
        server.awaitQuiet()
        after(400)

        assertEquals(listOf("Music"), shown())
        assertEquals(com.gesaracino.cithara.ui.section.SectionState.DATA_WITH_NOTICE, model.musicFolderState.value)
        assertEquals("the part failed", PullEnd.Error, model.pull.ends["folders"])
    }

    /** The reconnect that a pull's own answer causes finds the notes still marked failed by the read before. */
    @Test
    fun aReconnectWhileThePullAsksTheNotesOfAnAlbumDoesNotAskThemAgain() {
        val model = held(AlbumPageViewModel(application))
        model.setAlbum(server.owner, AlbumID3().apply { id = "al1"; name = "Album"; artistId = "ar1" })
        server.serverAnswers = false
        watch(model.albumInfo)
        server.awaitQuiet()
        server.serverAnswers = true
        server.forget()
        val latch = hold()
        server.otherwise = { if (it == "getAlbumInfo2") latch.await(20, TimeUnit.SECONDS); null }
        model.pull.pull()
        server.await("the pull asks the notes") { "getAlbumInfo2" in server.requests() }

        model.onReconnects(NetworkGraph.offlineMode.currentReconnects() + 1)
        server.awaitHeld()
        latch.countDown()
        server.awaitQuiet()

        assertEquals(1, server.requests().count { it == "getAlbumInfo2" })
    }

    private companion object {
        val servers = AtomicInteger()
    }
}
