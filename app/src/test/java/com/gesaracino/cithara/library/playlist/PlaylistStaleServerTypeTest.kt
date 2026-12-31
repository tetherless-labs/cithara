@file:OptIn(ExperimentalOkHttpApi::class) // mockwebserver3 is experimental in OkHttp 5.0.0-alpha.14

package com.gesaracino.cithara.library.playlist

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.library.playlist.SimulatedPlaylistServer.Kind
import com.gesaracino.cithara.subsonic.models.Child
import kotlinx.coroutines.runBlocking
import okhttp3.ExperimentalOkHttpApi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The type the phone stored says that the server keeps the visibility, and the server that answers has become an
 * Ampache, which makes a playlist public with a replacement of its songs (BS-000-713, BS-000-740). No edit of a private
 * playlist makes it public, whether the answer names Ampache or no type: at its first attempt, after Retry, after "Apply
 * my edit" and in a group saved offline. Of a public playlist, every edit that reads first asks and the playlist stays
 * public; the plain rename, which trusts the stored type and reads nothing, makes it private: the one known limit.
 * No choice is made in any case here.
 */
@RunWith(AndroidJUnit4::class)
class PlaylistStaleServerTypeTest {
    private val storedTypes = listOf("navidrome", "gonic", "lms", "nextcloud music")
    private val both = listOf(true, false)

    private enum class Edit { LIST_REPLACED, NEW_ORDER, FIRST_REMOVED, UNDO, RENAME, ADDITION, SECOND_REMOVED }

    private enum class Path { FIRST, RETRY, APPLY_MY_EDIT }

    /** What an edit comes to: its write and the server's content after it, or (null) it waits for the choice. */
    private data class Arrives(val write: String, val name: String = "Old", val songs: String = "s1,s2,s3")

    /**
     * A replacement waits, and so does the removal of the first song where the answer names Ampache, where it is one.
     * Where the answer names no type that removal is an update of position 0, which Ampache drops: the write is accepted
     * and the song stays. After "Apply my edit" both removals are replacements and wait.
     */
    private fun expected(edit: Edit, path: Path, named: Boolean): Arrives? = when (edit) {
        Edit.LIST_REPLACED, Edit.NEW_ORDER, Edit.UNDO -> null
        Edit.RENAME -> Arrives("updatePlaylist name=New", name = "New")
        Edit.ADDITION -> Arrives("updatePlaylist songIdToAdd=s4", songs = "s1,s2,s3,s4")
        Edit.SECOND_REMOVED -> Arrives("updatePlaylist songIndexToRemove=1", songs = "s1,s3").takeIf { path != Path.APPLY_MY_EDIT }
        Edit.FIRST_REMOVED -> Arrives("updatePlaylist songIndexToRemove=0").takeIf { !named && path != Path.APPLY_MY_EDIT }
    }

    private fun stale(stored: String, named: Boolean, known: Boolean, block: VisibilityPhone.(SimulatedPlaylistServer) -> Unit) {
        val server = SimulatedPlaylistServer(Kind.AMPACHE)
        server.public = false
        server.sendsType = named
        server.songs.add("s3")
        VisibilityPhone(server, stored).use {
            it.knows(known, "s1", "s2", "s3")
            it.block(server)
        }
    }

    private fun VisibilityPhone.make(edit: Edit) {
        when (edit) {
            // "Edit songs": the editor saves the whole list.
            Edit.LIST_REPLACED -> check(runBlocking {
                outbox.enqueue(VisibilityPhone.SERVER, changes.current(VisibilityPhone.SERVER), VisibilityPhone.ID, null,
                    null, listOf("s2", "s3"))
            })
            Edit.NEW_ORDER -> reorder("s3", "s2", "s1")
            Edit.FIRST_REMOVED -> remove(0)
            Edit.UNDO -> check(runBlocking {
                outbox.enqueueTracks(VisibilityPhone.SERVER, changes.current(VisibilityPhone.SERVER), VisibilityPhone.ID,
                    "undo", null, listOf("s1", "s4", "s2", "s3").map(::Child), emptyList(), null)
            })
            Edit.RENAME -> rename("New")
            Edit.ADDITION -> add("s4")
            Edit.SECOND_REMOVED -> remove(1)
        }
    }

    /** No request that can make a playlist public has left the phone. */
    private fun assertNothingPublished(at: String, server: SimulatedPlaylistServer) {
        assertFalse(at, server.public)
        for (write in server.writes) assertFalse("$at: $write", write.startsWith("createPlaylist") || "public=true" in write)
    }

    /** The edit as [path] sends it; on return the requests are those of the attempt that is judged. */
    private fun VisibilityPhone.attempt(at: String, server: SimulatedPlaylistServer, path: Path) {
        if (path != Path.FIRST) {
            // The first attempt is refused: the read where one comes first, else the write.
            val public = server.public
            server.readAnswer = { server.failure(50) }
            server.writeAnswer = { server.failure(50) }
            send()
            assertEquals(at, listOf("refused"), states())
            assertEquals(at, public, server.public)
            server.readAnswer = null
            server.writeAnswer = null
            server.requests.clear()
            if (path == Path.RETRY) retry() else resolve(applyMine = true)
        }
        send()
    }

    @Test fun noEditOfAPrivatePlaylistMakesItPublicUnderAStaleType() {
        for (stored in storedTypes) for (named in both) for (known in both) for (edit in Edit.entries)
            for (path in Path.entries) stale(stored, named, known) { server ->
                val at = "stored=$stored named=$named known=$known $edit $path"
                make(edit)
                attempt(at, server, path)
                assertNothingPublished(at, server)
                val arrives = expected(edit, path, named)
                if (arrives == null) {
                    assertEquals(at, emptyList<String>(), server.writes)
                    assertEquals(at, "public=false name=Old songs=s1,s2,s3 waiting=conflict_visibility", result())
                } else {
                    assertEquals(at, listOf(arrives.write), server.writes)
                    assertEquals(at, "public=false name=${arrives.name} songs=${arrives.songs} waiting=", result())
                }
            }
    }

    @Test fun editsSavedTogetherOfflineStopAtTheReplacementWhichWaits() {
        val groups = listOf(
            listOf(Edit.RENAME, Edit.ADDITION, Edit.NEW_ORDER),
            listOf(Edit.RENAME, Edit.LIST_REPLACED, Edit.ADDITION),
            listOf(Edit.ADDITION, Edit.UNDO, Edit.RENAME),
            listOf(Edit.NEW_ORDER, Edit.RENAME, Edit.ADDITION),
            listOf(Edit.RENAME, Edit.ADDITION, Edit.SECOND_REMOVED),
        )
        for (stored in storedTypes) for (named in both) for (known in both) for (group in groups)
            stale(stored, named, known) { server ->
                val at = "stored=$stored named=$named known=$known $group"
                group.forEach { make(it) }
                send()
                assertNothingPublished(at, server)
                val delivered = group.takeWhile { expected(it, Path.FIRST, named) != null }
                assertEquals(at, delivered.size, server.writes.size)
                val waiting = group.size - delivered.size
                assertEquals(at, if (waiting == 0) emptyList() else
                    listOf("conflict_visibility") + List(waiting - 1) { "pending" }, states())
                assertEquals(at, if (Edit.RENAME in delivered) "New" else "Old", server.name)
            }
    }

    @Test fun ofAPublicPlaylistEveryEditThatReadsFirstAsksUnderAStaleTypeAndAnswersWithoutAType() {
        for (stored in storedTypes) for (edit in Edit.entries - Edit.RENAME) for (path in Path.entries)
            stale(stored, named = false, known = true) { server ->
                val at = "stored=$stored $edit $path"
                server.public = true
                make(edit)
                attempt(at, server, path)
                assertEquals(at, emptyList<String>(), server.writes)
                assertEquals(at, "public=true name=Old songs=s1,s2,s3 waiting=conflict_visibility", result())
            }
    }

    /**
     * The known limit: the app knows the server as one that keeps the visibility and sends a plain rename without reading
     * first. The server behind the address has become an Ampache, so the rename makes a public playlist private.
     */
    @Test fun knownLimit_aPlainRenameUnderAStaleTypeMakesAPublicPlaylistPrivate() {
        for (stored in storedTypes) for (named in both) for (path in Path.entries) stale(stored, named, known = true) { server ->
            val at = "stored=$stored named=$named $path"
            server.public = true
            rename("New")
            attempt(at, server, path)
            assertEquals(at, listOf("updatePlaylist name=New"), server.writes)
            assertEquals(at, "public=false name=New songs=s1,s2,s3 waiting=", result())
        }
    }
}
