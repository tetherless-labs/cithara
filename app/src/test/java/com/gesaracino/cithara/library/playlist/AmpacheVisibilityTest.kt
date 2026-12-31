@file:kotlin.OptIn(ExperimentalOkHttpApi::class) // mockwebserver3 is experimental in OkHttp 5.0.0-alpha.14
@file:OptIn(markerClass = [UnstableApi::class])

package com.gesaracino.cithara.library.playlist

import android.content.Context
import android.content.SharedPreferences
import android.os.Looper
import androidx.annotation.OptIn
import androidx.lifecycle.Observer
import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.App
import com.gesaracino.cithara.R
import com.gesaracino.cithara.library.LibraryGraph
import com.gesaracino.cithara.library.outbox.OutboxWriteClient
import com.gesaracino.cithara.library.remote.LibraryRemoteDataSourceFactory
import com.gesaracino.cithara.library.server.ActiveServer
import com.gesaracino.cithara.library.server.ServerIdObserver
import com.gesaracino.cithara.model.Server
import com.gesaracino.cithara.subsonic.models.Child
import com.gesaracino.cithara.subsonic.models.Playlist
import com.gesaracino.cithara.subsonic.profile.ServerPolicies
import com.gesaracino.cithara.subsonic.profile.ServerProfile
import com.gesaracino.cithara.subsonic.profile.ServerProfileStore
import com.gesaracino.cithara.testutil.subsonic.SubsonicClientRule
import com.gesaracino.cithara.ui.fragment.PlaylistChangesCard
import com.gesaracino.cithara.util.Preferences
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.ExperimentalOkHttpApi
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import java.net.InetAddress
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * An edit of a playlist on a server that treats the visibility as Ampache 8.4.0 does, and what the user is told when
 * the change cannot be sent safely.
 *
 * The server here is a simulation, not evidence about a server. What it does follows what was measured on Ampache 8.4.0
 * (`AmpacheSpecificSuite#updatePlaylistWithoutPublicMakesThePlaylistPrivate` and
 * `AmpacheSpecificSuite#aReplaceByPlaylistIdPublishesAPrivatePlaylistAndAnswersNoPlaylist`):
 * - `updatePlaylist` without `public` makes the playlist private. Measured for a rename and for an added song. A removed
 *   song without `public` was not measured; the simulation assumes the same;
 * - `public=true` and `public=false` are honoured;
 * - a full replacement of the songs (`createPlaylist` with `playlistId`) does the opposite: it makes the playlist public.
 *
 * The explanation is read the way the playlist page reads it: the page state of [PlaylistMetadataBridge] over the app's
 * database, the card of [PlaylistChangesCard] and its string.
 */
@RunWith(AndroidJUnit4::class)
class AmpacheVisibilityTest {
    private val mock = MockWebServer()

    @get:Rule
    val subsonic = SubsonicClientRule.forMockServer(mock)

    /** A server entry of this test alone: the app's database lives longer than a test. */
    private val serverId = "ampache-visibility-${servers.incrementAndGet()}"

    @Volatile private var serverName = "Old"
    @Volatile private var serverPublic = false
    private val songs = CopyOnWriteArrayList(listOf("s1", "s2"))
    /** Every request that changes a playlist, with what it says about the name and the visibility. */
    private val writes = CopyOnWriteArrayList<String>()

    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private val database get() = LibraryGraph.database

    /** `ActiveServer` reads the preferences of the Application of the first test that touched it, in the whole JVM. */
    private val activeServerPreferences: SharedPreferences by lazy {
        val observer = (ActiveServer::class.java.getDeclaredField("observer\$delegate").apply { isAccessible = true }
            .get(null) as Lazy<*>).value as ServerIdObserver
        ServerIdObserver::class.java.getDeclaredField("prefs").apply { isAccessible = true }.get(observer) as SharedPreferences
    }

    @Before
    fun setUp() {
        mock.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val url = request.requestUrl!!
                val operation = url.pathSegments.last()
                val name = url.queryParameter("name")
                val visibility = url.queryParameterValues("public")
                when (operation) {
                    "getPlaylist" -> {
                        val entries = songs.joinToString(",") { """{"id":"$it","title":"$it"}""" }
                        return json(""","playlist":{"id":"p1","name":"$serverName","songCount":${songs.size},"public":$serverPublic,"entry":[$entries]}""")
                    }
                    "updatePlaylist", "createPlaylist", "deletePlaylist" -> writes += "$operation name=$name public=$visibility"
                }
                when (operation) {
                    "updatePlaylist" -> {
                        name?.let { serverName = it }
                        url.queryParameterValues("songIndexToRemove").map { it!!.toInt() }.sortedDescending()
                            .forEach { songs.removeAt(it) }
                        url.queryParameterValues("songIdToAdd").forEach { songs.add(it!!) }
                        serverPublic = visibility.lastOrNull() == "true"
                    }
                    "createPlaylist" -> if (url.queryParameter("playlistId") != null) {
                        songs.clear()
                        url.queryParameterValues("songId").forEach { songs.add(it!!) }
                        serverPublic = true
                    }
                }
                return json("")
            }
        }
        mock.start(InetAddress.getByName("127.0.0.1"), 0)
        subsonic.signIn()
        ServerProfileStore().put(serverId, ServerProfile(type = "ampache", serverVersion = "8.4.0"))
    }

    @After
    fun tearDown() {
        try {
            ServerProfileStore().remove(serverId)
            runBlocking(Dispatchers.IO) {
                database.libraryMaintenanceDao().purgeServer(serverId)
                database.serverDao().getById(serverId)?.let { database.serverDao().delete(it) }
            }
        } finally {
            mock.shutdown()
        }
    }

    @Test
    fun aRenameThatCannotKeepAPublicPlaylistPublicWaitsAndSaysWhy() {
        // The phone knows the playlist as private; another device has made it public since. On this server an update
        // without a visibility would make it private again, and the visibility the phone knows must not be sent.
        val outcome = outcomeOfAnEdit(serverPublicNow = true) { epoch, outbox ->
            outbox.enqueue(serverId, epoch, "p1", "New", null, null)
        }

        val why = whyItWaits(R.string.playlist_visibility_state_public, R.string.playlist_visibility_reason_every_change)
        assertTrue(outcome, outcome == waitsAndSaysWhy(why, serverPublicNow = true))
    }

    @Test
    fun aFullReplacementOfAPrivatePlaylistWaitsAndSaysWhy() {
        // Without its first song, the list can only be sent to this server whole, which would publish the playlist.
        val outcome = outcomeOfAnEdit(serverPublicNow = false) { epoch, outbox ->
            outbox.enqueueTracks(serverId, epoch, "p1", "remove", listOf(Child("s1"), Child("s2")), listOf(Child("s2")),
                emptyList(), 0)
        }

        val why = whyItWaits(R.string.playlist_visibility_state_private, R.string.playlist_visibility_reason_whole_list)
        assertEquals(waitsAndSaysWhy(why, serverPublicNow = false), outcome)
    }

    /** The change waits, the playlist page says why, and nothing on the server has changed. */
    private fun waitsAndSaysWhy(why: String, serverPublicNow: Boolean) = "waiting [conflict_visibility]; " +
        "explanation: $why; writes []; server name=Old public=$serverPublicNow"

    /** The card's message for one waiting change. */
    private fun whyItWaits(state: Int, reason: Int) = listOf(
        context.getString(state), context.getString(reason), context.getString(R.string.playlist_visibility_consequences),
        context.resources.getQuantityString(R.plurals.playlist_visibility_covers, 1, 1),
    ).joinToString("\n\n")

    /**
     * Queues [edit] of a playlist that the phone loaded as private, delivers it, and says in one line what then waits,
     * what the playlist page tells the user, what was written to the server and what the server holds.
     */
    private fun outcomeOfAnEdit(serverPublicNow: Boolean, edit: suspend (Long, PlaylistMetadataOutbox) -> Boolean): String {
        serverPublic = serverPublicNow
        val changes = LibraryGraph.serverChangeCounter
        val waiting = runBlocking(Dispatchers.IO) {
            database.serverDao().insertNew(Server(serverId, serverId, "synthetic", "synthetic",
                mock.url("/").toString().trimEnd('/'), 0, false, null))
            database.playlistDao().insertIfAbsentFor(serverId, Playlist("p1", "Old"))
            PlaylistDetailStore(database).save(serverId, Playlist("p1", "Old").apply { isUniversal = false; songCount = 2 },
                listOf(Child("s1"), Child("s2")))
            check(database.playlistDao().getAllSync(serverId).single().isUniversal == false) {
                "set-up: the phone does not know the playlist as private"
            }
            check(ServerPolicies.isActive(ServerPolicies.AMPACHE_ZERO_VALUED_PARAMETERS_DROPPED,
                ServerProfileStore().get(serverId), false)) { "set-up: the server is not taken for Ampache" }
            // An outbox of the test, so that nothing sends the change but the pass below.
            val outbox = PlaylistMetadataOutbox(database, changes, PlaylistRevision(),
                OutboxWriteClient(LibraryRemoteDataSourceFactory(database.serverDao())), {}, { _, _ -> }) { 1_000L }
            check(edit(changes.current(serverId), outbox)) { "set-up: not queued" }
            outbox.run(serverId)
            database.outboxDao().forKey(serverId, PlaylistMetadataOutbox.key("p1")).map { it.state }
        }
        val written = writes.toList()
        val server = "server name=$serverName public=$serverPublic"
        return "waiting $waiting; explanation: ${explanationOnThePage()}; writes $written; $server"
    }

    /** The text of the card of the playlist page, chosen as `PlaylistPageFragment.renderPendingChanges` chooses it. */
    private fun explanationOnThePage(): String {
        val state = pageState()
        if (!state.needsAttention) return "none"
        val card = PlaylistChangesCard.textFor(state, state.conflict?.state == "review")
        return PlaylistChangesCard.message(context.resources, card)?.toString() ?: "none"
    }

    /** What the playlist page observes for this playlist while its server is the active one. */
    private fun pageState(): PlaylistPendingState {
        val activeBefore = activeServerPreferences.getString(Preferences.SERVER_ID, null)
        val source = PlaylistMetadataBridge.observe("p1")
        var state: PlaylistPendingState? = null
        val observer = Observer<PlaylistPendingState?> { state = it }
        try {
            showServer(serverId)
            source.observeForever(observer)
            // The saved rows are read off the main thread; the bound only ends a run in which they never arrive.
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30)
            while (state?.resolvedId != "p1") {
                check(System.nanoTime() < deadline) { "the playlist page's state did not arrive" }
                shadowOf(Looper.getMainLooper()).idle()
                Thread.yield()
            }
        } finally {
            source.removeObserver(observer)
            showServer(activeBefore)
        }
        return state!!
    }

    private fun showServer(id: String?) {
        App.getInstance().preferences.edit().putString(Preferences.SERVER_ID, id).commit()
        activeServerPreferences.edit().putString(Preferences.SERVER_ID, id).commit()
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun json(extra: String) = MockResponse.Builder().addHeader("Content-Type", "application/json")
        .body("""{"subsonic-response":{"status":"ok","version":"1.16.1"$extra}}""").build()

    private companion object {
        val servers = AtomicInteger()
    }
}
