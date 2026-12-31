@file:kotlin.OptIn(ExperimentalOkHttpApi::class) // mockwebserver3 is experimental in OkHttp 5.0.0-alpha.14

package com.gesaracino.cithara.library.playlist

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.core.coroutines.DispatcherProvider
import com.gesaracino.cithara.library.outbox.PendingChangeKind
import com.gesaracino.cithara.library.outbox.PendingChangeState
import com.gesaracino.cithara.library.outbox.UnsentChangesList
import com.gesaracino.cithara.library.playlist.SimulatedPlaylistServer.Kind
import com.gesaracino.cithara.subsonic.models.Playlist
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.SocketPolicy
import okhttp3.ExperimentalOkHttpApi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * "Private" counts as done only when a read after the write shows the playlist private (BS-000-740): a server that
 * accepts `public=false` and leaves the playlist public is not taken at its word, the name and the songs that arrived
 * are not sent again, and what is left waits for the user or for a read.
 */
@OptIn(markerClass = [UnstableApi::class])
@RunWith(AndroidJUnit4::class)
class PlaylistPrivateProofTest {
    /** A server, the type stored for it, and whether its answers name it. */
    private enum class Setup(val kind: Kind, val stored: String, val named: Boolean) {
        AMPACHE(Kind.AMPACHE, "ampache", true),
        UNTYPED(Kind.AMPACHE, "ampache", false),
        NAVIDROME(Kind.NAVIDROME, "navidrome", true),
    }

    /** An edit under "private", and what the server holds of it once its name or songs have arrived. */
    private enum class Private(val content: String?, val title: String = "Old", val songs: String = "s1,s2") {
        VISIBILITY(null),
        RENAME("name=New", title = "New"),
        ADDITION("songIdToAdd=s3", songs = "s1,s2,s3"),
        REMOVAL("songIndexToRemove=1", songs = "s1"),
        RENAME_AND_VISIBILITY("name=New", title = "New"),
    }

    private fun phone(setup: Setup, public: Boolean = true, block: VisibilityPhone.(SimulatedPlaylistServer) -> Unit) {
        val server = SimulatedPlaylistServer(setup.kind)
        server.public = public
        server.sendsType = setup.named
        VisibilityPhone(server, setup.stored).use { it.block(server) }
    }

    /** The server that sets the visibility asks first; the one that keeps it delivers an edit that names "private". */
    private val cases = listOf(
        Setup.AMPACHE to Private.RENAME, Setup.AMPACHE to Private.ADDITION, Setup.AMPACHE to Private.REMOVAL,
        Setup.UNTYPED to Private.RENAME, Setup.UNTYPED to Private.ADDITION, Setup.UNTYPED to Private.REMOVAL,
        Setup.NAVIDROME to Private.VISIBILITY, Setup.NAVIDROME to Private.RENAME_AND_VISIBILITY,
    )

    private fun VisibilityPhone.make(edit: Private) {
        when (edit) {
            Private.VISIBILITY -> visibility(false)
            Private.RENAME -> rename("New")
            Private.ADDITION -> add("s3")
            Private.REMOVAL -> remove(1)
            Private.RENAME_AND_VISIBILITY -> renameAndSet("New", false)
        }
    }

    /** The write of [edit] under "private": `public=false` is left out where the answer names Ampache. */
    private fun write(setup: Setup, content: String?) = listOfNotNull("updatePlaylist", content,
        "public=false".takeIf { setup != Setup.AMPACHE }).let { words ->
        // The order of the request's parameters: name, public, songId, songIdToAdd, songIndexToRemove.
        words.sortedBy { if (it == "updatePlaylist") 0 else if (it.startsWith("name")) 1 else if (it.startsWith("public")) 2 else 3 }
            .joinToString(" ")
    }

    /** Where the edits wait at the first pass, nothing has been written and the user chooses "private". */
    private fun VisibilityPhone.chooseWhereAsked(): Boolean {
        if (server.writes.isNotEmpty()) return false
        check(choose(false))
        server.requests.clear()
        return true
    }

    /** The edit is made and sent under "private", up to the answer of the server to its write. */
    private fun VisibilityPhone.deliver(edit: Private) {
        knows(true)
        make(edit)
        send()
        if (chooseWhereAsked()) send()
    }

    private fun VisibilityPhone.listed() = runBlocking {
        UnsentChangesList({ db }, object : DispatcherProvider {
            override val main: CoroutineDispatcher = Dispatchers.IO
            override val default: CoroutineDispatcher = Dispatchers.IO
            override val io: CoroutineDispatcher = Dispatchers.IO
        }).list(VisibilityPhone.SERVER).map { "${it.kind} ${it.name} ${it.state} retry=${it.canRetry}" }
    }

    private fun row(name: String, state: PendingChangeState, retry: Boolean) =
        "${PendingChangeKind.PLAYLIST} $name $state retry=$retry"

    private fun VisibilityPhone.assertAsksWhetherToMakePrivate(at: String, changes: Int) {
        val question = question()!!
        assertEquals(at, PlaylistVisibilityReason.WOULD_MAKE_PRIVATE, question.reason)
        assertEquals(at, true, question.shown)
        assertEquals(at, true, question.mayMakePrivate)
        assertEquals(at, changes, question.changes)
        assertNotEquals("$at: nothing is shown as private", false, shownVisibility())
    }

    @Test fun aWriteThatLeavesThePlaylistPublicIsNotReportedAsPrivate() {
        for ((setup, edit) in cases) phone(setup) { server ->
            val at = "$setup $edit"
            server.ignoresPublic = true
            deliver(edit)
            assertEquals(at, listOf("getPlaylist", write(setup, edit.content), "getPlaylist"), server.requests.toList())
            assertEquals(at, "public=true name=${edit.title} songs=${edit.songs} waiting=conflict_visibility", result())
            assertAsksWhetherToMakePrivate(at, 1)
            assertEquals(at, listOf(row(edit.title, PendingChangeState.CONFLICT, false)), listed())

            // It waits: no further pass sends anything.
            server.requests.clear()
            send()
            assertEquals(at, emptyList<String>(), server.requests.toList())

            // "Apply and make private" again while the server still ignores it: the visibility alone, and the same answer.
            check(choose(false))
            send()
            assertEquals(at, listOf("getPlaylist", write(setup, null), "getPlaylist"), server.requests.toList())
            assertEquals(at, "public=true name=${edit.title} songs=${edit.songs} waiting=conflict_visibility", result())

            // And once the server does it: done, with nothing of the content sent again.
            server.ignoresPublic = false
            server.requests.clear()
            check(choose(false))
            send()
            assertEquals(at, listOf("getPlaylist", write(setup, null), "getPlaylist"), server.requests.toList())
            assertEquals(at, "public=false name=${edit.title} songs=${edit.songs} waiting=", result())
            assertEquals(at, false, shownVisibility())
            assertEquals(at, emptyList<String>(), listed())
        }
    }

    @Test fun thenMakePublicOrUseServerVersionOrDiscardEndsIt() {
        for ((setup, edit) in cases) for (answer in 0..2) phone(setup) { server ->
            val at = "$setup $edit answer=$answer"
            server.ignoresPublic = true
            deliver(edit)
            assertEquals(at, listOf("conflict_visibility"), states())
            server.requests.clear()
            when (answer) {
                0 -> check(choose(true))
                1 -> resolve(applyMine = false)
                else -> discard()
            }
            send()
            // The playlist is public already: nothing is left to write.
            assertEquals(at, emptyList<String>(), server.writes)
            assertEquals(at, "public=true name=${edit.title} songs=${edit.songs} waiting=", result())
        }
    }

    @Test fun editsSavedTogetherStopAtTheOneNotProvedAndAreSentOnceEach() {
        for (setup in Setup.entries) phone(setup) { server ->
            val at = "$setup"
            server.ignoresPublic = true
            knows(true)
            if (setup == Setup.NAVIDROME) renameAndSet("New", false) else rename("New")
            add("s3")
            remove(1)
            send()
            if (chooseWhereAsked()) send()
            assertEquals(at, listOf(write(setup, "name=New")), server.writes)
            assertEquals(at, "public=true name=New songs=s1,s2 waiting=conflict_visibility,pending,pending", result())
            assertAsksWhetherToMakePrivate(at, 3)

            server.ignoresPublic = false
            server.requests.clear()
            check(choose(false))
            send()
            // Where the server keeps the visibility, a later edit that names none is not followed by a read.
            val later = if (setup == Setup.NAVIDROME) listOf("getPlaylist", "updatePlaylist songIdToAdd=s3",
                "getPlaylist", "updatePlaylist songIndexToRemove=1")
            else listOf("getPlaylist", write(setup, "songIdToAdd=s3"), "getPlaylist",
                "getPlaylist", write(setup, "songIndexToRemove=1"), "getPlaylist")
            assertEquals(at, listOf("getPlaylist", write(setup, null), "getPlaylist") + later, server.requests.toList())
            assertEquals(at, "public=false name=New songs=s1,s3 waiting=", result())
        }
    }

    /** How the read after the write does not prove "private". */
    private enum class NoProof { FAILS, TIMES_OUT, SIGN_IN, DOES_NOT_SAY }

    private fun SimulatedPlaylistServer.withoutProof(how: NoProof) {
        afterWrite = {
            afterWrite = null
            when (how) {
                NoProof.FAILS -> readAnswer = { status(503) }
                NoProof.TIMES_OUT -> readAnswer = { MockResponse.Builder().socketPolicy(SocketPolicy.NoResponse).build() }
                NoProof.SIGN_IN -> readAnswer = { failure(40) }
                NoProof.DOES_NOT_SAY -> sendsFlag = false
            }
        }
    }

    private fun SimulatedPlaylistServer.readsAgain() {
        readAnswer = null
        sendsFlag = true
    }

    /** After the read that does not prove it: retry, discard, or a later pass, on a server that did or did not do it. */
    private enum class Then { PASS, RETRY, DISCARD }

    @Test fun aReadThatDoesNotShowItLeavesTheChangeNotConfirmed() {
        val some = listOf(Setup.AMPACHE to Private.RENAME, Setup.AMPACHE to Private.ADDITION,
            Setup.UNTYPED to Private.RENAME, Setup.NAVIDROME to Private.VISIBILITY)
        for ((setup, edit) in some) for (how in NoProof.entries) for (ignored in listOf(true, false))
            for (then in Then.entries) {
                // A missing flag means private on Navidrome.
                if (how == NoProof.DOES_NOT_SAY && setup == Setup.NAVIDROME) continue
                // A time-out is one more way of getting no answer, and waiting for it is slow: one case shows it, on the
                // server that stayed public. What follows each outcome is shown by the other ways.
                if (how == NoProof.TIMES_OUT &&
                    !(setup == Setup.AMPACHE && edit == Private.RENAME && then == Then.PASS && ignored)) continue
                phone(setup) { server ->
                    val at = "$setup $edit $how ignored=$ignored $then"
                    server.ignoresPublic = ignored
                    server.withoutProof(how)
                    deliver(edit)
                    assertEquals(at, listOf("getPlaylist", write(setup, edit.content), "getPlaylist"),
                        server.requests.toList())
                    assertEquals(at, listOf("uncertain"), states())
                    assertEquals(at, listOf(row(edit.title, PendingChangeState.UNCERTAIN, true)), listed())

                    server.readsAgain()
                    server.requests.clear()
                    when (then) {
                        Then.PASS -> Unit
                        Then.RETRY -> retry()
                        Then.DISCARD -> discard()
                    }
                    send()
                    assertEquals(at, emptyList<String>(), server.writes)
                    val waiting = if (then != Then.DISCARD && ignored) "conflict_visibility" else ""
                    assertEquals(at, "public=$ignored name=${edit.title} songs=${edit.songs} waiting=$waiting", result())
                    if (waiting.isNotEmpty()) assertAsksWhetherToMakePrivate(at, 1)
                }
            }
    }

    @Test fun nothingBehindAChangeThatIsNotConfirmedIsSent() {
        for (setup in Setup.entries) for (how in listOf(NoProof.FAILS, NoProof.SIGN_IN)) phone(setup) { server ->
            val at = "$setup $how"
            server.withoutProof(how)
            knows(true)
            if (setup == Setup.NAVIDROME) renameAndSet("New", false) else rename("New")
            add("s3")
            send()
            if (chooseWhereAsked()) send()
            send()
            assertEquals(at, listOf(write(setup, "name=New")), server.writes)
            assertEquals(at, "public=false name=New songs=s1,s2 waiting=uncertain,pending", result())
            server.readsAgain()
            send()
            assertEquals(at, "public=false name=New songs=s1,s2,s3 waiting=", result())
            assertEquals(at, 2, server.writes.size)
        }
    }

    @Test fun aProcessThatEndsBetweenTheWriteAndTheReadSendsNothingAgain() {
        for ((setup, edit) in cases) for (ignored in listOf(true, false)) phone(setup) { server ->
            val at = "$setup $edit ignored=$ignored"
            server.ignoresPublic = ignored
            knows(true)
            make(edit)
            send()
            // The server that keeps the visibility sent it at this first pass: it has its own loop below.
            if (!chooseWhereAsked()) return@phone
            val claimed = rows().first()
            server.replyAfterWrite = { server.noAnswer() }
            send()
            server.replyAfterWrite = null
            endedWhileSending(claimed)
            server.requests.clear()
            send()
            assertEquals(at, emptyList<String>(), server.writes)
            // A change of songs stops as it does after any lost answer; a name or a visibility is compared.
            val waiting = when {
                edit == Private.ADDITION || edit == Private.REMOVAL -> "conflict"
                ignored -> "conflict_visibility"
                else -> ""
            }
            assertEquals(at, "public=$ignored name=${edit.title} songs=${edit.songs} waiting=$waiting", result())
        }
        for (edit in listOf(Private.VISIBILITY, Private.RENAME_AND_VISIBILITY)) for (ignored in listOf(true, false))
            phone(Setup.NAVIDROME) { server ->
                val at = "NAVIDROME $edit ignored=$ignored"
                server.ignoresPublic = ignored
                knows(true)
                make(edit)
                val claimed = rows().first()
                server.replyAfterWrite = { server.noAnswer() }
                send()
                server.replyAfterWrite = null
                endedWhileSending(claimed)
                server.requests.clear()
                send()
                assertEquals(at, emptyList<String>(), server.writes)
                val waiting = if (ignored) "conflict_visibility" else ""
                assertEquals(at, "public=$ignored name=${edit.title} songs=${edit.songs} waiting=$waiting", result())
            }
    }

    @Test fun whereTheServerDoesItOneReadMoreProvesEveryEditSavedTogether() {
        val kinds = listOf(Kind.AMPACHE to true, Kind.AMPACHE to false, Kind.NAVIDROME to true, Kind.GONIC to true,
            Kind.LMS to true, Kind.NEXTCLOUD to true)
        for ((kind, named) in kinds) {
            val server = SimulatedPlaylistServer(kind)
            server.public = true
            server.sendsType = named
            VisibilityPhone(server).use {
                with(it) {
                    val at = "$kind named=$named"
                    val ignores = kind == Kind.NEXTCLOUD
                    knows(false)
                    renameAndSet("New", false)
                    add("s3")
                    remove(1)
                    send()
                    if (!ignores) {
                        assertEquals(at, listOf("getPlaylist"), server.requests.toList())
                        check(choose(false))
                        server.requests.clear()
                        send()
                    }
                    val add = "updatePlaylist${if (kind == Kind.AMPACHE && !named) " public=false" else ""} songIdToAdd=s3"
                    val remove = "updatePlaylist${if (kind == Kind.AMPACHE && !named) " public=false" else ""} songIndexToRemove=1"
                    val expected = when (kind) {
                        // Every write sets the visibility: every one is proved.
                        Kind.AMPACHE -> listOf("getPlaylist",
                            "updatePlaylist name=New${if (named) "" else " public=false"}", "getPlaylist",
                            "getPlaylist", add, "getPlaylist", "getPlaylist", remove, "getPlaylist")
                        Kind.NEXTCLOUD -> listOf("getPlaylist", "updatePlaylist name=New", "getPlaylist", add,
                            "getPlaylist", remove)
                        // The write that names "private" is proved: one read more than before.
                        else -> listOf("getPlaylist", "updatePlaylist name=New public=false", "getPlaylist",
                            "getPlaylist", add, "getPlaylist", remove)
                    }
                    assertEquals(at, expected, server.requests.toList())
                    assertEquals(at, "public=$ignores name=New songs=s1,s3 waiting=", result())
                }
            }
        }
    }

    @Test fun aChosenPublicThatTheServerDoesNotDoIsNotShownAfterTheNextRead() {
        phone(Setup.NAVIDROME, public = false) { server ->
            server.ignoresPublic = true
            knows(false)
            visibility(true)
            send()
            assertEquals(listOf("getPlaylist", "updatePlaylist public=true"), server.requests.toList())
            assertTrue(rows().isEmpty())
            PlaylistDetailStore(db).save(VisibilityPhone.SERVER,
                Playlist(VisibilityPhone.ID, "Old").apply { isUniversal = server.public; songCount = 0 }, emptyList())
            assertEquals(false, shownVisibility())
        }
    }
}
