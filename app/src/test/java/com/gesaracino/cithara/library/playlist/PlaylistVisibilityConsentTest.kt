@file:kotlin.OptIn(okhttp3.ExperimentalOkHttpApi::class) // mockwebserver3 is experimental in OkHttp 5.0.0-alpha.14

package com.gesaracino.cithara.library.playlist

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.library.playlist.SimulatedPlaylistServer.Kind
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * How long the user's choice about a playlist's visibility holds (BS-000-740): not past a change made elsewhere, also
 * where the server's answers stop stating the visibility, and only for the changes it was made for.
 */
@RunWith(AndroidJUnit4::class)
class PlaylistVisibilityConsentTest {
    private val both = listOf(true, false)

    /**
     * A server of [kind]. [named]: its answers carry the type. [states]: they carry `public`; Navidrome and Gonic never
     * do for a private playlist.
     */
    private fun phone(kind: Kind, public: Boolean, named: Boolean = false, states: Boolean = true,
        block: VisibilityPhone.(SimulatedPlaylistServer) -> Unit) {
        val server = SimulatedPlaylistServer(kind)
        server.public = public
        server.sendsType = named
        server.sendsFlag = states
        VisibilityPhone(server).use { it.block(server) }
    }

    /** The edit that waits behind the first one under the same choice. */
    private enum class Second { ADDITION, NEW_ORDER, RENAME }

    private fun VisibilityPhone.make(second: Second) = when (second) {
        Second.ADDITION -> add("s4")
        Second.NEW_ORDER -> reorder("s3", "s2", "s1")
        Second.RENAME -> rename("New")
    }

    @Test fun aPrivacySetElsewhereAsksAgainWhereTheAnswersStopStatingTheVisibility() {
        // Before the first write: the card said "public", and the answer read for the write no longer says anything.
        for (kind in listOf(Kind.NAVIDROME, Kind.GONIC)) for (replacement in both) for (public in both)
            phone(kind, public = true) { server ->
                val at = "before the first write: $kind replacement=$replacement public=$public"
                knows(true)
                if (replacement) reorder("s2", "s1") else add("s3")
                send()
                assertEquals(at, true, question()!!.shown)
                choose(true)
                server.public = false // another client, before the choice is applied
                server.requests.clear()
                send()
                assertEquals(at, emptyList<String>(), server.writes)
                assertEquals(at, "public=false name=Old songs=s1,s2 waiting=conflict_visibility", result())
                assertNull(at, question()!!.shown)

                if (replacement && !public) {
                    assertFalse(at, question()!!.mayMakePrivate)
                    resolve(applyMine = false)
                    send()
                    assertEquals(at, emptyList<String>(), server.writes)
                    assertEquals(at, "public=false name=Old songs=s1,s2 waiting=", result())
                    return@phone
                }
                choose(public)
                send()
                val songs = if (replacement) "s2,s1" else "s1,s2,s3"
                val waiting = if (public) "" else "uncertain"
                assertEquals(at, "public=$public name=Old songs=$songs waiting=$waiting", result())
            }
        for (kind in listOf(Kind.NAVIDROME, Kind.GONIC)) for (second in Second.entries) for (restarted in both)
            for (public in both) {
                // "Apply and make private" is not offered for a new order; "Use server version" is the other answer.
                phone(kind, public = true) { server ->
                    val at = "$kind $second restarted=$restarted public=$public"
                    knows(true)
                    add("s3")
                    make(second)
                    send()
                    assertEquals(at, true, question()!!.shown)
                    choose(true)
                    server.afterWrite = {
                        server.afterWrite = null
                        server.public = false // another client, between the two writes
                        if (restarted) server.readAnswer = { server.status(503) }
                    }
                    server.requests.clear()
                    send()
                    if (restarted) {
                        assertEquals(at, listOf("retry"), states())
                        restart()
                        server.readAnswer = null
                        send()
                    }
                    assertEquals(at, listOf("updatePlaylist public=true songIdToAdd=s3"), server.writes)
                    assertEquals(at, "public=false name=Old songs=s1,s2,s3 waiting=conflict_visibility", result())
                    assertNull(at, question()!!.shown)

                    server.requests.clear()
                    if (second == Second.NEW_ORDER && !public) {
                        assertFalse(at, question()!!.mayMakePrivate)
                        resolve(applyMine = false)
                        send()
                        assertEquals(at, emptyList<String>(), server.writes)
                        assertEquals(at, "public=false name=Old songs=s1,s2,s3 waiting=", result())
                        return@phone
                    }
                    choose(public)
                    send()
                    val name = if (second == Second.RENAME) "New" else "Old"
                    val songs = when (second) {
                        Second.ADDITION -> "s1,s2,s3,s4"
                        Second.NEW_ORDER -> "s3,s2,s1"
                        Second.RENAME -> "s1,s2,s3"
                    }
                    // These answers leave `public` out of a private playlist, so "private" cannot be read back.
                    val waiting = if (public) "" else "uncertain"
                    assertEquals(at, "public=$public name=$name songs=$songs waiting=$waiting", result())
                }
            }
    }

    @Test fun aVisibilityStatedAfterTheChoiceCountsAsMuchAsTheOneTheCardShowed() =
        phone(Kind.NAVIDROME, public = false) { server ->
            // Private: the answer has no flag, and the card says "not known".
            knows(null)
            reorder("s2", "s1")
            rename("New")
            send()
            assertNull(question()!!.shown)
            choose(true)
            // Another client makes it private after the replacement; the read after the first step had said public.
            server.afterWrite = { if (server.writes.size == 2) server.public = false }
            server.requests.clear()
            send()
            assertEquals(listOf("updatePlaylist public=true", "createPlaylist songId=s2,s1"), server.writes)
            assertEquals("public=false name=Old songs=s2,s1 waiting=conflict_visibility", result())
        }

    @Test fun aServerThatNeverStatesTheVisibilityAsksOnce() {
        // An Ampache that is only remembered is asked about every change.
        phone(Kind.AMPACHE, public = false, states = false) { server ->
            add("s3")
            add("s4")
            rename("New")
            send()
            assertNull(question()!!.shown)
            choose(true)
            send()
            assertEquals("public=true name=New songs=s1,s2,s3,s4 waiting=", result())
            assertEquals(3, server.writes.size)
        }
        // A server that is none of the five is asked about a new order; the step before it is read back as nothing.
        phone(Kind.OTHER, public = false, states = false) { server ->
            knows(null)
            reorder("s2", "s1")
            add("s3")
            rename("New")
            send()
            assertNull(question()!!.shown)
            choose(true)
            send()
            assertEquals("public=true name=New songs=s2,s1,s3 waiting=", result())
            assertEquals(4, server.writes.size)
        }
    }

    @Test fun aServerThatStatesTheVisibilityEveryTimeAsksOnce() {
        for (public in both) phone(Kind.AMPACHE, public = true) { server ->
            val at = "public=$public"
            add("s3")
            add("s4")
            rename("New")
            send()
            assertEquals(at, true, question()!!.shown)
            choose(public)
            send()
            assertEquals(at, "public=$public name=New songs=s1,s2,s3,s4 waiting=", result())
        }
    }

    @Test fun aChoiceStoredWithoutTheNoteCountsTheVisibilityAsStated() =
        phone(Kind.AMPACHE, public = false, states = false) { server ->
            add("s3")
            send()
            choose(true)
            val row = rows().single()
            val older = row.payload.replace("\"neverStated\":true", "\"unknownField\":true")
            assertTrue(older != row.payload)
            runBlocking { db.outboxDao().put(row.copy(payload = older)) }
            send()
            assertEquals("public=false name=Old songs=s1,s2 waiting=conflict_visibility", result())
            choose(true)
            send()
            assertEquals("public=true name=Old songs=s1,s2,s3 waiting=", result())
        }

    @Test fun afterTheAppAsksAgainNoWaitingChangeKeepsTheOldChoice() = phone(Kind.AMPACHE, public = true, named = true) { server ->
        knows(true)
        rename("One")
        rename("Two")
        send()
        choose(false)
        server.public = false // another client, before the choice is applied
        send()
        assertEquals("public=false name=Old songs=s1,s2 waiting=conflict_visibility,pending", result())

        discard(0)
        server.public = true // and back
        server.requests.clear()
        send()
        assertEquals(emptyList<String>(), server.writes)
        assertEquals("public=true name=Old songs=s1,s2 waiting=conflict_visibility", result())
    }

    @Test fun aChoiceCoversOnlyTheChangesBeforeOneInAnotherState() = phone(Kind.AMPACHE, public = true, named = true) { server ->
        knows(true)
        rename("One")
        add("s3")
        rename("Two")
        rename("Three")
        send()
        runBlocking { db.outboxDao().put(rows()[2].copy(state = "review")) }
        val before = rows()

        val question = question()!!
        assertEquals(2, question.changes)
        assertEquals(before.take(2).map { "${it.operationId}:${it.revision}" }, question.token)
        choose(true)
        val after = rows()
        assertEquals(listOf(true, true, false, false), after.map { "\"consent\"" in it.payload })
        assertEquals(before.drop(2), after.drop(2))

        server.requests.clear()
        send()
        assertEquals("public=true name=One songs=s1,s2,s3 waiting=review,pending", result())
    }
}
