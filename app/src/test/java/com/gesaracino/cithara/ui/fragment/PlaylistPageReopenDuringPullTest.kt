package com.gesaracino.cithara.ui.fragment

import android.os.Bundle
import android.widget.TextView
import androidx.lifecycle.ViewModelProvider
import androidx.navigation.fragment.NavHostFragment
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.App
import com.gesaracino.cithara.R
import com.gesaracino.cithara.library.LibraryGraph
import com.gesaracino.cithara.repository.PlaylistRepository
import com.gesaracino.cithara.subsonic.models.Child
import com.gesaracino.cithara.subsonic.models.Playlist
import com.gesaracino.cithara.util.Constants
import com.gesaracino.cithara.viewmodel.PlaylistPageViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import okhttp3.ExperimentalOkHttpApi
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.shadows.ShadowChoreographer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * The playlist page is left while its pull runs, the playlist is changed from another screen and the change is
 * delivered, and the page is opened again before the pull has ended: it shows the change.
 */
@OptIn(ExperimentalOkHttpApi::class)
@RunWith(AndroidJUnit4::class)
class PlaylistPageReopenDuringPullTest : RealScreenTest() {

    private val navController
        get() = (activity.supportFragmentManager.findFragmentById(R.id.nav_host_fragment) as NavHostFragment).navController

    private fun openPage() =
        navController.navigate(R.id.playlistPageFragment, Bundle().apply { putParcelable(Constants.PLAYLIST_OBJECT, Playlist("p1", "List")) })

    private fun songs(vararg names: String) = server.ok(
        ""","playlist":{"id":"p1","name":"List","songCount":${names.size},"entry":[""" +
            names.joinToString(",") { """{"id":"$it","albumId":"al1","title":"Song $it"}""" } + "]}",
    )

    private fun shownSongs() = views(activity.window.decorView).filterIsInstance<TextView>().filter { it.isShown }
        .map { it.text.toString() }.filter { it.startsWith("Song ") }.map { it.removePrefix("Song ") }

    private fun reads() = server.named().count { it == "getPlaylist(p1)" }

    private fun settle() {
        quiet()
        after(2_000)
        quiet()
    }

    private fun step() {
        server.awaitHeld()
        after(500)
        server.awaitHeld()
    }

    private fun removeFromAnotherScreen(vararg names: String) {
        PlaylistRepository().enqueueRemovePlaylistTrack("p1", names.map { Child(id = it, title = "Song $it") }, 0,
            object : PlaylistRepository.AddToPlaylistCallback {
                override fun onSuccess() = Unit
                override fun onFailure() = Unit
                override fun onAllSkipped() = Unit
            })
    }

    /** The outbox's delivery of what waits. */
    private fun deliver() {
        runBlocking(Dispatchers.IO) {
            val outbox = LibraryGraph.database.outboxDao()
            outbox.forServer(subsonic.serverId).forEach { outbox.acknowledge(it.serverId, it.operationId, it.revision) }
        }
    }

    @Test
    fun openedAgainAfterAChangeDeliveredDuringItsPullThePageShowsTheChange() {
        openedAgainAfterAChange { songs("one", "two") }
    }

    @Test
    fun openedAgainAfterAChangeAPullThatThenFailsLeavesTheChangeShown() {
        openedAgainAfterAChange { mockwebserver3.MockResponse.Builder().code(500).build() }
    }

    /** [pullAnswer] is how the pull's read, held until the page is opened again, ends. */
    private fun openedAgainAfterAChange(pullAnswer: () -> mockwebserver3.MockResponse) {
        answerOnTheMainThread(App.getSubsonicClientInstance(false).playlistClient, "playlistService")
        server.otherwise = { if (it == "getPlaylist") songs("one", "two") else null }
        start()
        openPage()
        settle()
        ShadowChoreographer.setPaused(false)
        assertEquals(listOf("one", "two"), shownSongs())

        // The pull's answer is held, and was taken before the change.
        val older = CountDownLatch(1).also { latches += it }
        val later = CountDownLatch(1).also { latches += it }
        val asked = AtomicInteger()
        server.otherwise = {
            when {
                it != "getPlaylist" -> server.dropped().takeIf { _ -> it != "ping" }
                asked.getAndIncrement() == 0 -> { older.await(20, TimeUnit.SECONDS); pullAnswer() }
                else -> { later.await(20, TimeUnit.SECONDS); songs("two") }
            }
        }
        ViewModelProvider(activity)[PlaylistPageViewModel::class.java].pull.pull()
        step()
        navController.navigateUp()
        step()
        removeFromAnotherScreen("one", "two")
        step()
        deliver()
        step()
        val readsBeforeOpening = reads()
        openPage()
        step()
        older.countDown()
        step()
        later.countDown()
        settle()

        assertEquals(listOf("two"), shownSongs())
        // The user left the page while the pull ran, so nothing of that pull is said, and the new read brought the list.
        assertEquals(emptyList<String>(), bars())
        assertEquals(false, ViewModelProvider(activity)[PlaylistPageViewModel::class.java].songsLoadFailed.value)
        assertEquals("opening again sends one new read", readsBeforeOpening + 1, reads())
    }
}
