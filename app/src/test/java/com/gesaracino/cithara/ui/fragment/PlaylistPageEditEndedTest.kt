package com.gesaracino.cithara.ui.fragment

import android.os.Bundle
import android.widget.TextView
import androidx.lifecycle.ViewModelProvider
import androidx.navigation.fragment.NavHostFragment
import com.gesaracino.cithara.App
import com.gesaracino.cithara.R
import com.gesaracino.cithara.library.LibraryGraph
import com.gesaracino.cithara.repository.PlaylistRepository
import com.gesaracino.cithara.subsonic.models.Playlist
import com.gesaracino.cithara.util.Constants
import com.gesaracino.cithara.viewmodel.PlaylistPageViewModel
import kotlinx.coroutines.Dispatchers
import okhttp3.ExperimentalOkHttpApi
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.shadows.ShadowChoreographer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import androidx.test.ext.junit.runners.AndroidJUnit4

/**
 * The playlist page and an edit of its songs that waits to be sent: the view model outlives the page, so a page made
 * again reads the songs after an end of the edit that the page before did not see.
 */
@OptIn(ExperimentalOkHttpApi::class)
@RunWith(AndroidJUnit4::class)
class PlaylistPageEditEndedTest : RealScreenTest() {

    private val navController
        get() = (activity.supportFragmentManager.findFragmentById(R.id.nav_host_fragment) as NavHostFragment).navController

    private fun openPage() =
        navController.navigate(R.id.playlistPageFragment, Bundle().apply { putParcelable(Constants.PLAYLIST_OBJECT, Playlist("p1", "List")) })

    private fun songs(vararg names: String) = server.ok(
        ""","playlist":{"id":"p1","name":"List","songCount":${names.size},"entry":[""" +
            names.joinToString(",") { """{"id":"$it","albumId":"al1","title":"Song $it"}""" } + "]}",
    )

    private fun serverHas(vararg names: String) {
        server.otherwise = { if (it == "getPlaylist") songs(*names) else null }
    }

    private fun unreachableButForThePing() {
        server.otherwise = { if (it == "ping") null else server.dropped() }
    }

    private fun texts() = views(activity.window.decorView).filterIsInstance<TextView>().filter { it.isShown }.map { it.text.toString() }
    private fun shownSongs() = texts().filter { it.startsWith("Song ") }.map { it.removePrefix("Song ") }
    private fun editWaits() = inWindow(R.id.playlist_pending_label).isNotEmpty()
    private fun reads() = server.named().count { it == "getPlaylist(p1)" }

    private fun rows() = runBlocking(Dispatchers.IO) { LibraryGraph.database.outboxDao().forServer(subsonic.serverId) }

    private fun settle() {
        quiet()
        after(2_000)
        quiet()
    }

    /** The page is open with these songs, and the first is removed while the server cannot be reached. */
    private fun removeTheFirstSong(vararg names: String) {
        val client = App.getSubsonicClientInstance(false).playlistClient
        answerOnTheMainThread(client, "playlistService")
        serverHas(*names)
        start()
        openPage()
        settle()
        ShadowChoreographer.setPaused(false)
        assertEquals(names.toList(), shownSongs())
        unreachableButForThePing()
        ViewModelProvider(activity)[PlaylistPageViewModel::class.java].removeSong("p1", 0, object : PlaylistRepository.AddToPlaylistCallback {
            override fun onSuccess() = Unit
            override fun onFailure() = Unit
            override fun onAllSkipped() = Unit
        })
        settle()
        assertEquals(names.drop(1), shownSongs())
        assertTrue("the edit waits", editWaits())
    }

    private fun leave() {
        navController.navigateUp()
        settle()
    }

    private fun deliver() {
        runBlocking(Dispatchers.IO) {
            rows().forEach { LibraryGraph.database.outboxDao().acknowledge(it.serverId, it.operationId, it.revision) }
        }
    }

    /** Opens the page and answers its read with [answer] only once the page has been told that nothing waits. */
    private fun openPageAndAnswerLate(answer: () -> MockResponse) {
        val late = CountDownLatch(1).also { latches += it }
        server.otherwise = {
            if (it != "getPlaylist") {
                null
            } else {
                late.await(20, TimeUnit.SECONDS)
                answer()
            }
        }
        openPage()
        server.awaitHeld()
        after(500)
        server.awaitHeld()
        late.countDown()
        settle()
    }

    @Test
    fun deliveredWhileClosedAndTheReadFailsIsSaid() {
        removeTheFirstSong("one")
        leave()
        deliver()
        settle()
        val before = reads()
        openPageAndAnswerLate { server.dropped() }
        assertTrue("the page reads", reads() > before)
        assertTrue("the failure is said: ${texts()}", text(R.string.section_update_failed) in texts())
        assertTrue("Retry is offered", inWindow(R.id.playlist_tracks_retry).isNotEmpty())
    }

    @Test
    fun deliveredWhileClosedTheServersNewListIsShown() {
        removeTheFirstSong("one", "two")
        leave()
        deliver()
        settle()
        openPageAndAnswerLate { songs("two", "three") }
        assertEquals(listOf("two", "three"), shownSongs())
        assertTrue("nothing waits", !editWaits())
    }

    @Test
    fun givenUpWhileClosedTheServersListIsShown() {
        removeTheFirstSong("one", "two")
        leave()
        val epoch = LibraryGraph.serverChangeCounter.current(subsonic.serverId)
        rows().forEach { assertTrue(runBlocking(Dispatchers.IO) { LibraryGraph.playlistMetadataOutbox.discard(it, epoch) }) }
        serverHas("one", "two", "three")
        settle()
        openPage()
        settle()
        assertEquals(listOf("one", "two", "three"), shownSongs())
        assertTrue("nothing waits", !editWaits())
    }

    @Test
    fun aRotationWhileTheEditWaitsReadsNothingAndKeepsTheEdit() {
        removeTheFirstSong("one", "two")
        val before = reads()
        controller!!.recreate()
        settle()
        assertEquals(before, reads())
        assertEquals(listOf("two"), shownSongs())
        assertTrue("the edit waits", editWaits())
    }

    @Test
    fun openedAgainWhileTheEditWaitsAndDeliveredAfterwards() {
        removeTheFirstSong("one", "two")
        leave()
        openPage()
        settle()
        assertEquals(listOf("two"), shownSongs())
        assertTrue("the edit waits", editWaits())
        serverHas("two", "three")
        deliver()
        settle()
        assertEquals(listOf("two", "three"), shownSongs())
        assertTrue("nothing waits", !editWaits())
    }
}
