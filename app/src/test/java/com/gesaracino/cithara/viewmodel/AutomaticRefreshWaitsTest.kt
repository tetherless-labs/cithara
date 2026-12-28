package com.gesaracino.cithara.viewmodel

import android.app.Application
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import com.gesaracino.cithara.library.LibraryGraph
import com.gesaracino.cithara.testutil.subsonic.SubsonicClientRule
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import mockwebserver3.MockWebServer
import okhttp3.ExperimentalOkHttpApi
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import java.util.concurrent.atomic.AtomicInteger

/**
 * What the app refreshes by itself waits while the server is marked unreachable (ADR-005 005-1, 005-3), a forced pass
 * too: `force` says that saved data does not count as fresh, not that the user asked. Only a pull does that
 * ([PullIsTheAttemptTest]). Each call is also made with a server that answers, which shows that it asks then.
 */
@OptIn(ExperimentalOkHttpApi::class)
@RunWith(ParameterizedRobolectricTestRunner::class)
class AutomaticRefreshWaitsTest(private val call: Call) {
    private val mock = MockWebServer()

    @get:Rule
    val subsonic = SubsonicClientRule.forMockServer(mock, serverId = "automatic-refresh-${servers.incrementAndGet()}")

    private val server by lazy { PullScreensHarness(mock, subsonic) }
    private val application: Application = ApplicationProvider.getApplicationContext()
    private val screen = CoroutineScope(Dispatchers.Default + Job())
    private val models = ViewModelStore()

    @Before
    fun setUp() {
        server.setUp()
    }

    @After
    fun tearDown() {
        screen.cancel()
        models.clear()
        server.tearDown()
    }

    /** [prepare] puts what the call needs in place (a screen that is open) and returns the call itself. */
    class Call(private val name: String, val prepare: AutomaticRefreshWaitsTest.() -> (() -> Unit)) {
        override fun toString() = name
    }

    private fun <T : ViewModel> held(model: T): T {
        val factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <V : ViewModel> create(modelClass: Class<V>): V = model as V
        }
        return ViewModelProvider(models, factory)[model.javaClass]
    }

    private fun show(rows: Flow<*>) {
        screen.launch { rows.collect() }
    }

    private fun pass(work: suspend () -> Unit): () -> Unit = { screen.launch { work() } }

    private fun prepared(): () -> Unit {
        val act = call.prepare(this)
        server.awaitQuiet()
        return act
    }

    private fun sentBy(act: () -> Unit): List<String> {
        server.forget()
        act()
        server.awaitQuiet()
        return server.requests()
    }

    @Test
    fun aServerMarkedUnreachableIsNotAsked() {
        val act = prepared()
        server.markServerUnreachable()

        assertEquals(emptyList<String>(), sentBy(act))
    }

    @Test
    fun aServerThatAnswersIsAsked() {
        val act = prepared()

        assertTrue("the control: this call does ask", sentBy(act).isNotEmpty())
    }

    companion object {
        private val servers = AtomicInteger()
        private const val LIST = "frequent"

        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
        fun calls(): List<Array<Any>> = listOf(
            Call("the Library tab's catalogue and artist index") {
                val model = held(LibraryViewModel(application))
                ({ model.refreshCatalogueAndArtistIndex() })
            },
            Call("a forced album catalogue pass") { pass { LibraryGraph.albumRepository.refreshCatalogue(true) } },
            Call("a forced artist index pass") { pass { LibraryGraph.artistRepository.refreshArtistIndex(true) } },
            Call("a forced album list pass") { pass { LibraryGraph.albumRepository.refreshAlbumList(LIST, true) } },
            Call("a forced album list") { ({ LibraryGraph.albumRepository.refreshAlbumListAsync(LIST, true) }) },
            Call("the album list of another folder") { ({ LibraryGraph.albumRepository.refreshAlbumListCachedAsync(LIST) }) },
            Call("a forced genre pass") { pass { LibraryGraph.genreCatalogueRepository.refresh() } },
            Call("a forced playlist pass") { pass { LibraryGraph.playlistCatalogueRepository.refresh() } },
            Call("the playlists after a change") {
                ({
                    val serverId = subsonic.serverId
                    LibraryGraph.playlistCatalogueGateway.acceptedMutation(serverId, LibraryGraph.serverChangeCounter.current(serverId), null)
                    Unit
                })
            },
            Call("a forced bookmark pass") {
                val model = held(HomeViewModel(application))
                ({ model.syncBookmarks(true, null) })
            },
            Call("the albums on screen after a server change") {
                show(LibraryGraph.albumRepository.observeCatalogue(flowOf(Unit)))
                ({ LibraryGraph.albumRepository.onServerChanged(subsonic.serverId) })
            },
            Call("an album list on screen after a server change") {
                show(LibraryGraph.albumRepository.observeAlbumList(LIST))
                ({ LibraryGraph.albumRepository.onServerChanged(subsonic.serverId) })
            },
            Call("the artists on screen after a server change") {
                show(LibraryGraph.artistRepository.observeArtistIndex(flowOf(Unit)))
                ({ LibraryGraph.artistRepository.onServerChanged(subsonic.serverId) })
            },
            Call("the genres on screen after a server change") {
                show(LibraryGraph.genreCatalogueRepository.observe())
                ({ LibraryGraph.genreCatalogueRepository.onServerChanged(subsonic.serverId) })
            },
            Call("the playlists on screen after a server change") {
                show(LibraryGraph.playlistCatalogueRepository.observe())
                ({ LibraryGraph.playlistCatalogueRepository.onServerChanged(subsonic.serverId) })
            },
        ).map { arrayOf(it as Any) }
    }
}
