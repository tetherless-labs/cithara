@file:kotlin.OptIn(okhttp3.ExperimentalOkHttpApi::class) // mockwebserver3 is experimental in OkHttp 5.0.0-alpha.14

package com.gesaracino.cithara.library.playlist

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.library.playlist.SimulatedPlaylistServer.Kind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The maintainer's clarification of BS-000-740 (2026-12-31): which edits need another confirmation. A later edit that is
 * guaranteed to leave the visibility as it is goes out without one, once the edit before it that sets the visibility is
 * confirmed; every other one is asked about again; an unknown outcome is not a confirmation.
 */
@RunWith(AndroidJUnit4::class)
class PlaylistVisibilityClarificationTest {
    private val keeping = listOf(Kind.NAVIDROME, Kind.GONIC, Kind.LMS)
    private val both = listOf(true, false)

    private fun phone(kind: Kind, public: Boolean, block: VisibilityPhone.(SimulatedPlaylistServer) -> Unit) {
        val server = SimulatedPlaylistServer(kind)
        server.public = public
        VisibilityPhone(server).use { it.block(server) }
    }

    /** Another client changes the visibility after the first edit: after the read that proves "private", where one is made. */
    private fun SimulatedPlaylistServer.afterTheFirstEdit(proved: Boolean, change: () -> Unit) {
        afterWrite = {
            afterWrite = null
            if (proved) afterRead = { afterRead = null; change() } else change()
        }
    }

    /** The edit queued behind the one that sets the visibility. It names none. */
    private enum class Behind { RENAME, ADDITION, NEW_ORDER }

    /**
     * A group of two edits that waits for a question, the first of which sets the visibility: with a public playlist on
     * the server a change to private queued when the phone knew private, otherwise an addition with the switch queued when
     * the phone knew public. Returns what the first write is under [chosen].
     */
    private fun VisibilityPhone.askedGroup(server: SimulatedPlaylistServer, chosen: Boolean, behind: Behind = Behind.RENAME): String {
        val public = server.public
        knows(!public)
        if (public) renameAndSet("New", false) else add("s3", switch = true)
        val songs = if (public) listOf("s1", "s2") else listOf("s1", "s2", "s3")
        when (behind) {
            Behind.RENAME -> rename("Newer")
            Behind.ADDITION -> add("s4")
            Behind.NEW_ORDER -> reorder(*songs.reversed().toTypedArray())
        }
        send()
        assertEquals(listOf("conflict_visibility", "pending"), states())
        assertEquals(emptyList<String>(), server.writes)
        val named = if (public) "updatePlaylist name=New" else "updatePlaylist"
        val flag = if (chosen != public) " public=$chosen" else ""
        return named + flag + if (public) "" else " songIdToAdd=s3"
    }

    @Test fun aChangeElsewhereBeforeTheFirstWriteWritesNothingAsksAgainAndTheNewChoiceIsDelivered() {
        for (kind in keeping) for (public in both) for (chosen in both) {
            phone(kind, public) { server ->
                askedGroup(server, chosen)
                check(choose(chosen))
                server.public = !public
                send()
                assertEquals("$kind F=$public V=$chosen", listOf("conflict_visibility", "pending"), states())
                assertEquals(emptyList<String>(), server.writes)
                assertEquals(!public, question()!!.shown)
                check(choose(chosen))
                send()
                assertEquals("$kind F=$public V=$chosen", emptyList<String>(), states())
                assertEquals(chosen, server.public)
                assertEquals("Newer", server.name)
                assertEquals(if (public) "s1,s2" else "s1,s2,s3", server.songs.joinToString(","))
                assertEquals("updatePlaylist name=Newer", server.writes.last())
                assertEquals(2, server.writes.size)
            }
        }
    }

    @Test fun whereTheVisibilityStaysAChangeElsewhereBetweenTheWritesStaysAndTheSecondEditNeedsNoQuestion() {
        for (kind in keeping) for (public in both) for (chosen in both) for (behind in Behind.entries) {
            phone(kind, public) { server ->
                val first = askedGroup(server, chosen, behind)
                val at = "$kind F=$public V=$chosen $behind"
                check(choose(chosen))
                var elsewhere = false
                server.afterTheFirstEdit(proved = "public=false" in first) {
                    elsewhere = !server.public
                    server.public = elsewhere
                }
                send()
                val songs = if (public) listOf("s1", "s2") else listOf("s1", "s2", "s3")
                val (second, name, after) = when (behind) {
                    Behind.RENAME -> Triple("updatePlaylist name=Newer", "Newer", songs)
                    Behind.ADDITION -> Triple("updatePlaylist songIdToAdd=s4", if (public) "New" else "Old", songs + "s4")
                    Behind.NEW_ORDER -> Triple("createPlaylist songId=${songs.reversed().joinToString(",")}",
                        if (public) "New" else "Old", songs.reversed())
                }
                assertEquals(at, listOf(first, second), server.writes)
                assertEquals(at, "public=$elsewhere name=$name songs=${after.joinToString(",")} waiting=", result())
            }
        }
        // Nextcloud Music ignores the field: nothing is asked, and nothing names a visibility in the second write.
        for (public in both) phone(Kind.NEXTCLOUD, public = public) { server ->
            knows(false)
            add("s3", switch = true)
            rename("Newer")
            server.afterWrite = { server.public = !server.public; server.afterWrite = null }
            send()
            assertEquals(listOf("updatePlaylist public=true songIdToAdd=s3", "updatePlaylist name=Newer"), server.writes)
            assertEquals("public=${!public} name=Newer songs=s1,s2,s3 waiting=", result())
        }
    }

    @Test fun whereTheVisibilityDoesNotStayAChangeElsewhereBetweenTheWritesAsksAgain() {
        // Ampache, the playlist public: the question is about every change.
        for (chosen in both) phone(Kind.AMPACHE, public = true) { server ->
            knows(true)
            rename("New")
            add("s3")
            send()
            check(choose(chosen))
            server.afterTheFirstEdit(proved = !chosen) { server.public = !chosen }
            send()
            assertEquals("V=$chosen", listOf(if (chosen) "updatePlaylist name=New public=true" else "updatePlaylist name=New"),
                server.writes)
            assertEquals("public=${!chosen} name=New songs=s1,s2 waiting=conflict_visibility", result())
            assertEquals(!chosen, question()!!.shown)
            send()
            assertEquals(1, server.writes.size)
            check(choose(chosen))
            send()
            assertEquals("public=$chosen name=New songs=s1,s2,s3 waiting=", result())
        }
        // Ampache that the phone knows nothing about, and a server that is none of the five: the switch asked.
        for (kind in listOf(Kind.AMPACHE, Kind.OTHER)) for (chosen in both) phone(kind, public = false) { server ->
            knows(if (kind == Kind.OTHER) true else null)
            add("s3", switch = true)
            rename("New")
            send()
            check(choose(chosen))
            server.afterTheFirstEdit(proved = !chosen) { server.public = !chosen }
            send()
            assertEquals("$kind V=$chosen", 1, server.writes.size)
            assertTrue(server.writes.single().endsWith("songIdToAdd=s3"))
            assertEquals("$kind V=$chosen", "public=${!chosen} name=Old songs=s1,s2,s3 waiting=conflict_visibility", result())
            check(choose(chosen))
            send()
            assertEquals("public=$chosen name=New songs=s1,s2,s3 waiting=", result())
        }
    }

    @Test fun onAServerThatIsNotEstablishedAChangeElsewhereBetweenTheWritesAsksAgain() {
        for (kind in listOf(Kind.OTHER, Kind.OTHER_SETTING)) for (chosen in both) phone(kind, public = true) { server ->
            val at = "$kind V=$chosen"
            knows(true)
            rename("New")
            add("s3")
            send()
            check(choose(chosen))
            server.afterTheFirstEdit(proved = !chosen) { server.public = !chosen }
            send()
            assertEquals(at, 1, server.writes.size)
            assertEquals(at, "public=${!chosen} name=New songs=s1,s2 waiting=conflict_visibility", result())
            check(choose(chosen))
            send()
            assertEquals(at, "public=$chosen name=New songs=s1,s2,s3 waiting=", result())
        }
    }

    /** How the outcome of the first write stays unknown. */
    private enum class Lost { REPLY, GATEWAY, PROCESS }

    private fun VisibilityPhone.loseTheFirstWrite(server: SimulatedPlaylistServer, how: Lost) {
        val before = rows().first()
        server.replyAfterWrite = { if (how == Lost.GATEWAY) server.status(502) else server.noAnswer() }
        send()
        // The process ended with the request out: the row is as it was claimed, and nothing was recorded after it.
        if (how == Lost.PROCESS) endedWhileSending(before)
        server.replyAfterWrite = null
    }

    @Test fun nothingBehindAnEditWithAnUnknownOutcomeIsSentUntilAReadConfirmsIt() {
        for (how in Lost.entries) for (chosen in both) for (public in both) phone(Kind.NAVIDROME, public) { server ->
            knows(public)
            renameAndSet("New", chosen)
            add("s3")
            // The read before the next attempt fails: the outcome stays unknown.
            loseTheFirstWrite(server, how)
            server.readAnswer = { server.status(503) }
            restart()
            send()
            send()
            assertEquals("$how V=$chosen F=$public", 1, server.writes.size)
            assertEquals(listOf("s1", "s2"), server.songs.toList())
            assertEquals(2, rows().size)
            server.readAnswer = null
            restart()
            send()
            send()
            val first = "updatePlaylist name=New" + if (chosen != public) " public=$chosen" else ""
            // After a 502 the edit is sent again, after the others a read confirms it.
            val again = if (how == Lost.GATEWAY) listOf("updatePlaylist name=New") else emptyList()
            assertEquals("$how V=$chosen F=$public", listOf(first) + again + "updatePlaylist songIdToAdd=s3", server.writes)
            assertEquals("public=$chosen name=New songs=s1,s2,s3 waiting=", result())
        }
    }

    @Test fun onAmpacheNothingBehindAnUnknownOutcomeIsSentAndTheChoiceHoldsAfterTheConfirmation() {
        for (chosen in both) for (how in listOf(Lost.REPLY, Lost.PROCESS)) phone(Kind.AMPACHE, public = true) { server ->
            knows(true)
            rename("New")
            add("s3")
            send()
            check(choose(chosen))
            loseTheFirstWrite(server, how)
            server.readAnswer = { server.status(503) }
            send()
            assertEquals("$how V=$chosen", 1, server.writes.size)
            assertEquals(2, rows().size)
            server.readAnswer = null
            restart()
            send()
            val second = if (chosen) "updatePlaylist public=true songIdToAdd=s3" else "updatePlaylist songIdToAdd=s3"
            assertEquals("$how V=$chosen", second, server.writes.last())
            assertEquals("public=$chosen name=New songs=s1,s2,s3 waiting=", result())
        }
    }

    @Test fun anAdditionWithAnUnknownOutcomeKeepsEverythingBehindIt() {
        for (how in Lost.entries) for (kind in keeping + Kind.AMPACHE) phone(kind, public = false) { server ->
            knows(false)
            add("s3", switch = true)
            rename("New")
            reorder("s3", "s2", "s1")
            // Ampache asks nothing either: the phone knew private.
            loseTheFirstWrite(server, how)
            repeat(3) { restart(); send() }
            assertEquals("$kind $how", listOf("updatePlaylist public=true songIdToAdd=s3"), server.writes)
            assertEquals("public=true name=Old songs=s1,s2,s3 waiting=conflict,pending,pending", result())
        }
    }

    @Test fun anEditThatIsRefusedAsksForASignInOrWaitsKeepsEverythingBehindIt() {
        for (kind in keeping) {
            phone(kind, public = false) { server ->
                knows(false)
                add("s3", switch = true)
                rename("New")
                server.writeAnswer = { server.failure(50) }
                send()
                server.writeAnswer = null
                send()
                assertEquals(listOf("refused", "pending"), states())
                assertEquals("public=false name=Old songs=s1,s2 waiting=refused,pending", result())
            }
            phone(kind, public = false) { server ->
                knows(false)
                add("s3", switch = true)
                rename("New")
                server.writeAnswer = { server.failure(40) }
                send()
                server.writeAnswer = null
                send()
                assertEquals(listOf("auth", "pending"), states())
                assertEquals(1, server.writes.size)
            }
            phone(kind, public = true) { server ->
                askedGroup(server, chosen = false)
                send()
                restart()
                send()
                assertEquals(emptyList<String>(), server.writes)
                assertEquals("public=true name=Old songs=s1,s2 waiting=conflict_visibility,pending", result())
            }
        }
    }

    @Test fun threeEditsQueuedOfflineWithNoQuestionGoOutInOrderAndKeepAChangeMadeElsewhere() {
        for (kind in keeping + Kind.NEXTCLOUD) phone(kind, public = false) { server ->
            knows(false)
            add("s3", switch = true)
            rename("New")
            reorder("s3", "s2", "s1")
            var elsewhere = false
            server.afterWrite = { elsewhere = !server.public; server.public = elsewhere; server.afterWrite = null }
            send()
            assertEquals("$kind", listOf("updatePlaylist public=true songIdToAdd=s3", "updatePlaylist name=New",
                "createPlaylist songId=s3,s2,s1"), server.writes)
            assertEquals("public=$elsewhere name=New songs=s3,s2,s1 waiting=", result())
        }
    }

    @Test fun threeEditsQueuedOfflineStopAtAnUnknownFirstOutcome() {
        for (kind in keeping) for (public in both) for (how in listOf(Lost.REPLY, Lost.PROCESS)) phone(kind, public) { server ->
            knows(public)
            renameAndSet("New", !public)
            add("s3")
            reorder("s3", "s2", "s1")
            loseTheFirstWrite(server, how)
            server.readAnswer = { server.status(503) }
            restart()
            send()
            assertEquals(1, server.writes.size)
            assertEquals(3, rows().size)
            // Another client changes the visibility back before the outcome is known: it is not a confirmation.
            server.readAnswer = null
            server.public = public
            send()
            assertEquals("$kind $how $public", 1, server.writes.size)
            // Where "private" was wanted and the read says public, the app asks; a chosen "public" is compared again.
            assertEquals(if (public) "conflict_visibility" else "uncertain", states().first())
            if (public) check(choose(false)) else server.public = true
            send()
            assertEquals("public=${!public} name=New songs=s3,s2,s1 waiting=", result())
            val asked = if (public) listOf("updatePlaylist public=false") else emptyList()
            assertEquals(asked + "updatePlaylist songIdToAdd=s3" + "createPlaylist songId=s3,s2,s1", server.writes.drop(1))
        }
    }

    @Test fun aDiscardedEditLeavesPlainEditsBehindIt() {
        for (kind in keeping) phone(kind, public = true) { server ->
            askedGroup(server, chosen = false)
            check(choose(false))
            discard(0)
            send()
            assertEquals(listOf("updatePlaylist name=Newer"), server.writes)
            assertEquals("public=true name=Newer songs=s1,s2 waiting=", result())
        }
    }
}
