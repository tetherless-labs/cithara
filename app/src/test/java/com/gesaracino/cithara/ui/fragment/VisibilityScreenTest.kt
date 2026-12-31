package com.gesaracino.cithara.ui.fragment

import android.os.Bundle
import android.widget.TextView
import androidx.navigation.fragment.NavHostFragment
import com.gesaracino.cithara.App
import com.gesaracino.cithara.R
import com.gesaracino.cithara.library.LibraryGraph
import com.gesaracino.cithara.library.playlist.PlaylistDetailStore
import com.gesaracino.cithara.subsonic.models.Child
import com.gesaracino.cithara.subsonic.models.Playlist
import com.gesaracino.cithara.subsonic.profile.ServerProfile
import com.gesaracino.cithara.subsonic.profile.ServerProfileStore
import com.gesaracino.cithara.util.Constants
import com.google.gson.JsonParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import okhttp3.ExperimentalOkHttpApi
import org.junit.After
import org.robolectric.shadows.ShadowChoreographer

/**
 * The real playlist page over the app's own outbox database, against a mock server that answers as the given [type] and
 * holds one playlist `p1` with the songs `one` and `two` and the visibility [public] (null: the answer has no flag).
 */
@OptIn(ExperimentalOkHttpApi::class)
abstract class VisibilityScreenTest : RealScreenTest() {
    protected var type = "ampache"
    protected var public: Boolean? = true

    @After
    fun forgetTheServersProfile() {
        ServerProfileStore().remove(subsonic.serverId)
    }

    protected val navController
        get() = (activity.supportFragmentManager.findFragmentById(R.id.nav_host_fragment) as NavHostFragment).navController

    private fun playlist(): String {
        val flag = public?.let { ""","public":$it""" }.orEmpty()
        return ""","type":"$type","playlist":{"id":"p1","name":"List","songCount":2$flag,"entry":[""" +
            """{"id":"one","albumId":"al1","title":"Song one"},{"id":"two","albumId":"al1","title":"Song two"}]}"""
    }

    /** The server's type is stored, the app runs and the page of the playlist has read it. */
    protected fun openTheList(type: String = this.type, public: Boolean? = this.public) {
        this.type = type
        this.public = public
        answerOnTheMainThread(App.getSubsonicClientInstance(false).playlistClient, "playlistService")
        ServerProfileStore().put(subsonic.serverId, ServerProfile(type = type, refreshedAt = 1L))
        server.otherwise = { if (it == "getPlaylist") server.ok(playlist()) else null }
        start()
        openPage()
        settle()
        ShadowChoreographer.setPaused(false)
    }

    protected fun openPage() = navController.navigate(
        R.id.playlistPageFragment, Bundle().apply { putParcelable(Constants.PLAYLIST_OBJECT, Playlist("p1", "List")) },
    )

    /** What the phone holds of the playlist, without a request: the visibility it knows is [known]. */
    protected fun phoneKnows(known: Boolean?) = runBlocking(Dispatchers.IO) {
        LibraryGraph.database.playlistDao().insertFor(subsonic.serverId, Playlist("p1", "List"))
        PlaylistDetailStore(LibraryGraph.database).save(
            subsonic.serverId, Playlist("p1", "List").apply { isUniversal = known; songCount = 2 }, listOf(Child("one"), Child("two")),
        )
    }

    protected fun settle() {
        quiet()
        after(2_000)
        quiet()
    }

    protected fun rows() = runBlocking(Dispatchers.IO) { LibraryGraph.database.outboxDao().forServer(subsonic.serverId) }

    protected fun epoch() = LibraryGraph.serverChangeCounter.current(subsonic.serverId)

    protected fun send() {
        runBlocking(Dispatchers.IO) { LibraryGraph.playlistMetadataOutbox.run(subsonic.serverId) }
        settle()
    }

    protected fun rename(name: String) {
        check(runBlocking(Dispatchers.IO) {
            LibraryGraph.playlistMetadataOutbox.enqueue(subsonic.serverId, epoch(), "p1", name, null, null)
        })
        send()
    }

    protected fun reorder() {
        check(runBlocking(Dispatchers.IO) {
            LibraryGraph.playlistMetadataOutbox.enqueueTracks(
                subsonic.serverId, epoch(), "p1", "replace", null, listOf(Child("two"), Child("one")), emptyList(), null,
            )
        })
        send()
    }

    /** The choice stored with each waiting row: true public, false private, null none. */
    protected fun choices() = rows().map {
        JsonParser.parseString(it.payload).asJsonObject.getAsJsonObject("consent")?.get("chosen")?.asBoolean
    }

    protected fun writes() = server.named().filter { it.startsWith("updatePlaylist") || it.startsWith("createPlaylist") }

    protected fun shown(id: Int) = inWindow(id).map { (it as TextView).text.toString() }

    /** The card's buttons, top to bottom. */
    protected fun buttons(): List<android.widget.Button> =
        listOf(R.id.action_message_primary, R.id.action_message_secondary, R.id.action_message_tertiary)
            .flatMap { inWindow(it) }.map { it as android.widget.Button }

    protected fun labels() = buttons().map { it.text.toString() }

    protected fun tap(label: Int) {
        buttons().single { it.text.toString() == text(label) }.performClick()
        settle()
    }
}
