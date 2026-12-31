@file:kotlin.OptIn(ExperimentalOkHttpApi::class) // mockwebserver3 is experimental in OkHttp 5.0.0-alpha.14

package com.gesaracino.cithara.library.playlist

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.library.playlist.SimulatedPlaylistServer.Kind
import com.gesaracino.cithara.subsonic.models.Child
import kotlinx.coroutines.runBlocking
import okhttp3.ExperimentalOkHttpApi
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/**
 * No unnecessary question on the supported servers (BS-000-740). Navidrome, Gonic, LMS and Nextcloud Music, named by
 * their answer, keep the visibility: no edit asks, everything is delivered and the visibility stays, whatever the phone
 * knew and whatever type was stored. Ampache, named, asks nothing about ordinary edits of a private playlist. The switch
 * "Mark the playlist as public" over a visibility changed elsewhere has its own tests.
 */
@RunWith(AndroidJUnit4::class)
class PlaylistSupportedServersTest {
    private val keeping = listOf(Kind.NAVIDROME, Kind.GONIC, Kind.LMS, Kind.NEXTCLOUD)
    private val both = listOf(true, false)
    private val knowledge = listOf(true, false, null)

    private enum class Edit(val content: String) {
        RENAME("name=New songs=s1,s2,s3"),
        ADDITION("name=Old songs=s1,s2,s3,s4"),
        SECOND_REMOVED("name=Old songs=s1,s3"),
        FIRST_REMOVED("name=Old songs=s2,s3"),
        NEW_ORDER("name=Old songs=s3,s2,s1"),
        LIST_REPLACED("name=Old songs=s2,s3"),
        UNDO("name=Old songs=s1,s4,s2,s3"),
    }

    private enum class Path { FIRST, RETRY, APPLY_MY_EDIT }

    private fun VisibilityPhone.make(edit: Edit) {
        when (edit) {
            Edit.RENAME -> rename("New")
            Edit.ADDITION -> add("s4")
            Edit.SECOND_REMOVED -> remove(1)
            Edit.FIRST_REMOVED -> remove(0)
            Edit.NEW_ORDER -> reorder("s3", "s2", "s1")
            // "Edit songs": the editor saves the whole list.
            Edit.LIST_REPLACED -> check(runBlocking {
                outbox.enqueue(VisibilityPhone.SERVER, changes.current(VisibilityPhone.SERVER), VisibilityPhone.ID, null,
                    null, listOf("s2", "s3"))
            })
            Edit.UNDO -> check(runBlocking {
                outbox.enqueueTracks(VisibilityPhone.SERVER, changes.current(VisibilityPhone.SERVER), VisibilityPhone.ID,
                    "undo", null, listOf("s1", "s4", "s2", "s3").map(::Child), emptyList(), null)
            })
        }
    }

    private fun phone(kind: Kind, stored: String?, public: Boolean, known: Boolean?,
        block: VisibilityPhone.(SimulatedPlaylistServer) -> Unit) {
        val server = SimulatedPlaylistServer(kind)
        server.public = public
        server.songs.add("s3")
        VisibilityPhone(server, stored).use {
            it.knows(known, "s1", "s2", "s3")
            it.block(server)
        }
    }

    /** The type stored is the right one, a wrong one, or none yet. */
    private fun storedTypes(kind: Kind) = listOf(kind.type, if (kind == Kind.AMPACHE) "navidrome" else "ampache", null)

    private fun VisibilityPhone.attempt(at: String, server: SimulatedPlaylistServer, path: Path) {
        if (path != Path.FIRST) {
            server.readAnswer = { server.failure(50) }
            server.writeAnswer = { server.failure(50) }
            send()
            assertEquals(at, listOf("refused"), states())
            server.readAnswer = null
            server.writeAnswer = null
            if (path == Path.RETRY) retry() else resolve(applyMine = true)
        }
        send()
    }

    @Test fun noEditAsksOnAServerThatKeepsTheVisibility() {
        for (kind in keeping) for (stored in storedTypes(kind)) for (public in both) for (known in knowledge)
            for (edit in Edit.entries) for (path in Path.entries) phone(kind, stored, public, known) { server ->
                val at = "$kind stored=$stored public=$public known=$known $edit $path"
                make(edit)
                attempt(at, server, path)
                assertEquals(at, "public=$public ${edit.content} waiting=", result())
            }
    }

    @Test fun editsSavedTogetherOfflineAskNothingOnAServerThatKeepsTheVisibility() {
        val group = listOf(Edit.RENAME, Edit.ADDITION, Edit.SECOND_REMOVED)
        val groups = listOf(group, group + Edit.NEW_ORDER, listOf(Edit.NEW_ORDER, Edit.RENAME, Edit.ADDITION))
        for (kind in keeping) for (stored in storedTypes(kind)) for (public in both) for (known in knowledge)
            for (edits in groups) phone(kind, stored, public, known) { server ->
                val at = "$kind stored=$stored public=$public known=$known $edits"
                edits.forEach { make(it) }
                send()
                assertEquals(at, emptyList<String>(), states())
                assertEquals(at, "New", server.name)
                assertEquals(at, public, server.public)
                assertEquals(at, edits.size, server.writes.size)
            }
    }

    @Test fun ampacheAsksNothingAboutOrdinaryEditsOfAPrivatePlaylist() {
        val ordinary = listOf(Edit.RENAME, Edit.ADDITION, Edit.SECOND_REMOVED)
        for (stored in storedTypes(Kind.AMPACHE)) for (known in knowledge) {
            for (edit in ordinary) for (path in Path.entries) phone(Kind.AMPACHE, stored, false, known) { server ->
                val at = "stored=$stored known=$known $edit $path"
                make(edit)
                // "Apply my edit" writes a removal as the whole list, which Ampache is asked about.
                if (path == Path.APPLY_MY_EDIT && edit == Edit.SECOND_REMOVED) return@phone
                attempt(at, server, path)
                assertEquals(at, "public=false ${edit.content} waiting=", result())
            }
            phone(Kind.AMPACHE, stored, false, known) { _ ->
                val at = "stored=$stored known=$known together"
                ordinary.forEach { make(it) }
                send()
                assertEquals(at, "public=false name=New songs=s1,s3,s4 waiting=", result())
            }
        }
    }
}
