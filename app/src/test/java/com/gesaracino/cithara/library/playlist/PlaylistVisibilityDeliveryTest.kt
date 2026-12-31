@file:kotlin.OptIn(okhttp3.ExperimentalOkHttpApi::class) // mockwebserver3 is experimental in OkHttp 5.0.0-alpha.14

package com.gesaracino.cithara.library.playlist

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.database.outbox.OutboxEntry
import com.gesaracino.cithara.library.album.LibraryJson
import com.gesaracino.cithara.library.playlist.SimulatedPlaylistServer.Kind
import com.gesaracino.cithara.subsonic.models.Child
import com.gesaracino.cithara.subsonic.models.Playlist
import com.gesaracino.cithara.subsonic.profile.PlaylistWritePolicy
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import mockwebserver3.MockResponse
import mockwebserver3.SocketPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * How edits of a playlist are delivered without changing its visibility by themselves (BS-000-713, -405, -740): the
 * first attempt, the question, the user's choice and everything that can happen around them, over a simulated server.
 * Each case checks the visibility, the name and the songs on the server, the requests and what still waits.
 */
@RunWith(AndroidJUnit4::class)
class PlaylistVisibilityDeliveryTest {
    private val both = listOf(true, false)
    private val keeping = listOf(Kind.NAVIDROME, Kind.GONIC, Kind.LMS, Kind.NEXTCLOUD)

    private fun phone(kind: Kind, public: Boolean, storedType: String? = kind.type,
        block: VisibilityPhone.(SimulatedPlaylistServer) -> Unit) {
        val server = SimulatedPlaylistServer(kind)
        server.public = public
        VisibilityPhone(server, storedType).use { it.block(server) }
    }

    /** Changes the visibility on the server once, as another client would, after the next write. */
    private fun SimulatedPlaylistServer.elsewhereAfterTheNextWrite(public: Boolean) {
        afterWrite = { this.public = public; afterWrite = null }
    }

    @Test fun anAddedSongLeavesAPublicAmpachePlaylistPublicAndWaits() = phone(Kind.AMPACHE, public = true) { server ->
        knows(true)
        add("s3")
        send()
        assertEquals("public=true name=Old songs=s1,s2 waiting=conflict_visibility", result())
        assertEquals(emptyList<String>(), server.writes)
    }

    @Test fun aSongAddedWithTheSwitchAsksBeforeItOverwritesAPrivacyChosenElsewhere() =
        phone(Kind.NAVIDROME, public = false) { server ->
            knows(true)
            add("s3", switch = true)
            send()
            assertEquals("public=false name=Old songs=s1,s2 waiting=conflict_visibility", result())
            assertEquals(emptyList<String>(), server.writes)
        }

    private enum class Edit { RENAME, ADD, SWITCH, REMOVE, REORDER }

    private val unestablished = listOf(Kind.OTHER, Kind.OTHER_SETTING)

    /** Every edit, on every kind of server, public or private, with the phone knowing each or nothing. */
    @Test fun theFirstAttemptOfEveryEditFollowsTheServersPolicy() {
        for (kind in Kind.entries) for (public in both) for (known in listOf(true, false, null)) for (edit in Edit.entries)
            phone(kind, public) { server ->
                knows(known)
                when (edit) {
                    Edit.RENAME -> rename("New")
                    Edit.ADD -> add("s3")
                    Edit.SWITCH -> add("s3", switch = true)
                    Edit.REMOVE -> remove(1)
                    Edit.REORDER -> reorder("s2", "s1")
                }
                send()
                val at = "$kind F=$public B=$known $edit"
                val keeps = kind in keeping
                // Navidrome and Gonic leave the flag out of a private playlist: a saved one without it is private.
                val knew = known ?: false.takeIf { kind == Kind.NAVIDROME || kind == Kind.GONIC }
                val asks = when (edit) {
                    // A server that is none of the five is not established: a public playlist waits for the choice.
                    Edit.RENAME, Edit.ADD, Edit.REMOVE -> public && (kind == Kind.AMPACHE || kind in unestablished)
                    Edit.REORDER -> !keeps
                    Edit.SWITCH -> kind != Kind.NEXTCLOUD && !public && knew != false
                }
                if (asks) {
                    assertEquals(at, "public=$public name=Old songs=s1,s2 waiting=conflict_visibility", result())
                    assertEquals(at, emptyList<String>(), server.writes)
                    return@phone
                }
                val named = edit == Edit.SWITCH && (kind == Kind.NEXTCLOUD || !public || !keeps)
                val flag = if (named) " public=true" else ""
                val write = when (edit) {
                    Edit.RENAME -> "updatePlaylist name=New"
                    Edit.ADD, Edit.SWITCH -> "updatePlaylist$flag songIdToAdd=s3"
                    Edit.REMOVE -> "updatePlaylist songIndexToRemove=1"
                    Edit.REORDER -> "createPlaylist songId=s2,s1"
                }
                assertEquals(at, listOf(write), server.writes)
                val after = when {
                    kind.setsVisibility -> named // An update without `public=true` leaves or makes it private.
                    kind == Kind.NEXTCLOUD -> public
                    else -> public || named
                }
                val name = if (edit == Edit.RENAME) "New" else "Old"
                val songs = when (edit) {
                    Edit.RENAME -> "s1,s2"
                    Edit.ADD, Edit.SWITCH -> "s1,s2,s3"
                    Edit.REMOVE -> "s1"
                    Edit.REORDER -> "s2,s1"
                }
                assertEquals(at, "public=$after name=$name songs=$songs waiting=", result())
            }
    }

    /** Another client changes the visibility between the read and the write. */
    @Test fun aChangeBetweenTheReadAndTheWriteStaysWhereTheServerKeepsIt() {
        for (kind in keeping + Kind.OTHER) for (public in both) for (edit in Edit.entries - Edit.SWITCH) {
            if (kind == Kind.OTHER && edit == Edit.REORDER) continue
            phone(kind, public) { server ->
                knows(public)
                when (edit) {
                    Edit.RENAME -> rename("New")
                    Edit.ADD -> add("s3")
                    Edit.REMOVE -> remove(1)
                    else -> reorder("s2", "s1")
                }
                server.afterRead = { server.public = !public; server.afterRead = null }
                // Read as public on a server that is not established: the edit waits and nothing is written.
                if (kind == Kind.OTHER && public) {
                    send()
                    assertEquals("$kind $edit F=$public", "public=false name=Old songs=s1,s2 waiting=conflict_visibility", result())
                    assertEquals(emptyList<String>(), server.writes)
                    return@phone
                }
                // A rename for a server known to keep the visibility needs no read: the change comes before the write.
                if (edit == Edit.RENAME && kind != Kind.OTHER) server.public = !public
                send()
                assertEquals("$kind $edit F=$public", !public, server.public)
                assertEquals(1, server.writes.size)
                assertFalse(server.writes.single(), "public=" in server.writes.single())
                assertEquals(emptyList<String>(), states())
            }
        }
        // An accepted limit: on Ampache a playlist made public in that moment is private again.
        phone(Kind.AMPACHE, public = false) { server ->
            knows(false)
            rename("New")
            server.afterRead = { server.public = true; server.afterRead = null }
            send()
            assertEquals("public=false name=New songs=s1,s2 waiting=", result())
        }
    }

    @Test fun threeEditsQueuedOfflineAreSentUnderTheVisibilityFoundThen() {
        for (kind in listOf(Kind.AMPACHE, Kind.NAVIDROME)) phone(kind, public = true) { server ->
            knows(true)
            rename("New")
            add("s3")
            remove(1)
            server.public = false
            send()
            assertEquals("$kind", "public=false name=New songs=s1,s3 waiting=", result())
            assertEquals(listOf("updatePlaylist name=New", "updatePlaylist songIdToAdd=s3",
                "updatePlaylist songIndexToRemove=1"), server.writes)
        }
    }

    @Test fun retryAndApplyMyEditBuildEditsWithoutAChoice() {
        phone(Kind.NAVIDROME, public = true) { server ->
            knows(true)
            rename("New")
            server.writeAnswer = { server.failure(50) }
            send()
            assertEquals(listOf("refused"), states())
            server.writeAnswer = null
            server.public = false
            retry()
            send()
            assertEquals("public=false name=New songs=s1,s2 waiting=", result())
            assertEquals("updatePlaylist name=New", server.writes.last())
        }
        phone(Kind.NAVIDROME, public = true) { server ->
            knows(true)
            rename("New")
            server.writeAnswer = { server.failure(50) }
            send()
            server.writeAnswer = null
            server.public = false
            resolve(applyMine = true)
            send()
            assertEquals("public=false name=New songs=s1,s2 waiting=", result())
        }
        for (switch in both) phone(Kind.NAVIDROME, public = false) { server ->
            knows(false)
            add("s3", switch = switch)
            server.songs.add("x")
            send()
            assertEquals(listOf("conflict"), states())
            resolve(applyMine = true)
            send()
            assertEquals("public=$switch name=Old songs=s1,s2,x,s3 waiting=", result())
            assertEquals(listOf("updatePlaylist${if (switch) " public=true" else ""} songIdToAdd=s3"), server.writes)
        }
        // On Ampache the new rows ask again.
        phone(Kind.AMPACHE, public = true) { server ->
            knows(true)
            add("s3")
            send()
            check(choose(true))
            server.songs.add("x")
            send()
            assertEquals(listOf("conflict"), states())
            resolve(applyMine = true)
            send()
            assertEquals("public=true name=Old songs=s1,s2,x waiting=conflict_visibility", result())
            assertEquals(emptyList<String>(), server.writes)
        }
    }

    @Test fun anEditThatNamesAVisibilityAsksOnlyWhenItWouldOverwriteOneThePhoneDidNotKnow() {
        // F equals W: nothing to write.
        for ((kind, value) in listOf(Kind.NAVIDROME to true, Kind.AMPACHE to false)) phone(kind, public = value) { server ->
            knows(value)
            visibility(value)
            send()
            assertEquals(emptyList<String>(), server.writes)
            assertEquals("public=$value name=Old songs=s1,s2 waiting=", result())
        }
        // F differs and the phone knew F: the user's own change.
        for (public in both) phone(Kind.NAVIDROME, public) { server ->
            knows(public)
            visibility(!public)
            send()
            assertEquals(listOf("updatePlaylist public=${!public}"), server.writes)
            assertEquals("public=${!public} name=Old songs=s1,s2 waiting=", result())
        }
        // Ampache drops `public=false`: the update without it makes the playlist private, and a read confirms it.
        phone(Kind.AMPACHE, public = true) { server ->
            knows(true)
            visibility(false)
            send()
            assertEquals(listOf("updatePlaylist"), server.writes)
            assertEquals("public=false name=Old songs=s1,s2 waiting=", result())
        }
        // The phone knew another value, or none: it asks, in both directions.
        for (public in both) phone(Kind.LMS, public) { server ->
            knows(!public)
            visibility(!public)
            server.public = public
            send()
            assertEquals("public=$public name=Old songs=s1,s2 waiting=conflict_visibility", result())
            assertEquals(emptyList<String>(), server.writes)
            val reason = if (public) PlaylistVisibilityReason.WOULD_MAKE_PRIVATE else PlaylistVisibilityReason.WOULD_PUBLISH
            assertEquals(reason, question()!!.reason)
            assertEquals("a visibility that waits is not shown as the playlist's", public, shownVisibility())
        }
        phone(Kind.LMS, public = false) { server ->
            knows(null)
            visibility(true)
            send()
            assertEquals("public=false name=Old songs=s1,s2 waiting=conflict_visibility", result())
            assertEquals(emptyList<String>(), server.writes)
        }
    }

    @Test fun oneChoiceDeliversTheWholeGroupInOrderInOnePass() {
        for (chosen in both) phone(Kind.AMPACHE, public = true) { server ->
            knows(true)
            rename("New")
            add("s3")
            remove(1)
            send()
            assertEquals(listOf("conflict_visibility", "pending", "pending"), states())
            val question = question()!!
            assertEquals(PlaylistVisibilityQuestion(true, PlaylistWritePolicy.SETS, PlaylistVisibilityReason.EVERY_CHANGE,
                mayMakePrivate = true, changes = 3, token = question.token), question)
            assertEquals(3, question.token.size)
            assertEquals("New", shownName())
            assertTrue(choose(chosen))
            assertEquals("storing the choice sends nothing", emptyList<String>(), server.writes)
            assertEquals(listOf("pending", "pending", "pending"), states())
            send()
            val flag = if (chosen) " public=true" else ""
            assertEquals(listOf("updatePlaylist name=New$flag", "updatePlaylist$flag songIdToAdd=s3",
                "updatePlaylist$flag songIndexToRemove=1"), server.writes)
            assertEquals("public=$chosen name=New songs=s1,s3 waiting=", result())
        }
    }

    /** The whole list is written again at the start, in the middle or at the end of the group. */
    @Test fun aGroupThatReplacesTheListIsNeverMadePrivateAndPublishesOnlyAfterTheChoice() {
        val orders: List<List<VisibilityPhone.() -> Unit>> = listOf(
            listOf({ reorder("s2", "s1") }, { rename("New") }, { add("s3") }),
            listOf({ rename("New") }, { reorder("s2", "s1") }, { add("s3") }),
            listOf({ rename("New") }, { add("s3") }, { reorder("s2", "s1", "s3") }))
        for ((index, order) in orders.withIndex()) for (public in both) phone(Kind.AMPACHE, public) { server ->
            knows(public)
            order.forEach { it() }
            send()
            val at = "order $index F=$public"
            // On a private playlist a rename or a song ahead of the replacement goes out as usual.
            val ahead = if (public) 0 else index
            assertEquals(at, ahead, server.writes.size)
            assertEquals(at, public, server.public)
            val question = question()!!
            assertFalse(at, question.mayMakePrivate)
            assertEquals(at, PlaylistVisibilityReason.WHOLE_LIST, question.reason)
            assertEquals(at, 3 - ahead, question.changes)
            assertFalse("private is not offered", choose(false))
            assertEquals(ahead, server.writes.size)
            assertTrue(choose(true))
            send()
            assertEquals(at, emptyList<String>(), states())
            assertEquals(at, true, server.public)
            assertEquals("New", server.name)
            assertEquals("s2,s1,s3", server.songs.joinToString(","))
            val replacement = server.writes.indexOfFirst { it.startsWith("createPlaylist") }
            assertTrue(at, server.writes.take(replacement).any { it.startsWith("updatePlaylist") && "public=true" in it } || public)
            assertEquals(1, server.writes.count { it.startsWith("createPlaylist") })
        }
    }

    @Test fun aReplacementOnAPrivatePlaylistIsPrecededByTheStepThatMakesItPublic() = phone(Kind.AMPACHE, public = false) { server ->
        knows(false)
        reorder("s2", "s1")
        send()
        check(choose(true))
        server.requests.clear()
        send()
        assertEquals(listOf("getPlaylist", "updatePlaylist public=true", "getPlaylist", "createPlaylist songId=s2,s1"),
            server.requests.toList())
        assertEquals("public=true name=Old songs=s2,s1 waiting=", result())
    }

    /** Also to the value that was chosen. */
    @Test fun aChangeElsewhereAsksAgainAndNothingIsWrittenAfterIt() {
        for (chosen in both) phone(Kind.AMPACHE, public = true) { server ->
            knows(true)
            rename("New")
            add("s3")
            send()
            check(choose(chosen))
            server.public = false
            send()
            assertEquals("V=$chosen", "public=false name=Old songs=s1,s2 waiting=conflict_visibility,pending", result())
            assertEquals(emptyList<String>(), server.writes)
            assertEquals(false, question()!!.shown)
            check(choose(chosen))
            // Under "private" the read that proves it follows the write; the change elsewhere comes after both.
            if (chosen) server.elsewhereAfterTheNextWrite(false)
            else server.afterWrite = { server.afterRead = { server.public = true; server.afterRead = null }; server.afterWrite = null }
            send()
            assertEquals("V=$chosen", 1, server.writes.size)
            assertEquals("public=${!chosen} name=New songs=s1,s2 waiting=conflict_visibility", result())
        }
    }

    /** The app's own first write made the playlist private; the second is not asked about, in a later pass. */
    @Test fun theAppsOwnWriteIsNotTakenForAChangeElsewhere() {
        for (chosen in both) phone(Kind.AMPACHE, public = true) { server ->
            knows(true)
            rename("New")
            add("s3")
            send()
            check(choose(chosen))
            // Under "private" the reads fail only after the one that proves it.
            val failing = { server.readAnswer = { server.status(503) } }
            server.afterWrite = {
                if (chosen) failing() else server.afterRead = { failing(); server.afterRead = null }
                server.afterWrite = null
            }
            send()
            assertEquals(listOf("retry"), states())
            server.readAnswer = null
            send()
            assertEquals("public=$chosen name=New songs=s1,s2,s3 waiting=", result())
            assertEquals(2, server.writes.size)
        }
    }

    /** The choice counts for the edits the card showed, and no others. */
    @Test fun anEditAddedAfterTheCardWasShownIsNotCoveredAndTheChoiceIsNotStored() {
        phone(Kind.AMPACHE, public = true) { server ->
            knows(true)
            rename("New")
            send()
            val token = question()!!.token
            add("s3")
            assertFalse(choose(true, token))
            assertFalse(choose(false, token))
            assertEquals(listOf("conflict_visibility", "pending"), states())
            send()
            assertEquals(emptyList<String>(), server.writes)
        }
        // Added after the choice: it follows the first attempt's rules.
        phone(Kind.AMPACHE, public = true) { server ->
            knows(true)
            rename("New")
            send()
            check(choose(true))
            add("s3")
            send()
            assertEquals("public=true name=New songs=s1,s2 waiting=conflict_visibility", result())
            assertEquals(1, question()!!.changes)
        }
        // An edit removed since the card was shown.
        phone(Kind.AMPACHE, public = true) { _ ->
            knows(true)
            rename("New")
            add("s3")
            send()
            val token = question()!!.token
            discard(1)
            assertFalse(choose(true, token))
        }
    }

    /** A new outbox on the same database. */
    @Test fun aRestartKeepsTheQuestionTheChoiceAndWhatWasDone() {
        phone(Kind.AMPACHE, public = true) { server ->
            knows(true)
            rename("New")
            add("s3")
            send()
            restart()
            send()
            assertEquals("public=true name=Old songs=s1,s2 waiting=conflict_visibility,pending", result())
            assertEquals(emptyList<String>(), server.writes)
            check(choose(false))
            restart()
            server.afterWrite = { server.readAnswer = { server.status(503) }; server.afterWrite = null }
            send()
            server.readAnswer = null
            restart()
            send()
            assertEquals("public=false name=New songs=s1,s2,s3 waiting=", result())
            assertEquals(2, server.writes.size)
        }
        // After the step: the replacement follows without another step.
        phone(Kind.AMPACHE, public = false) { server ->
            knows(false)
            reorder("s2", "s1")
            send()
            check(choose(true))
            server.afterWrite = { server.readAnswer = { server.status(503) }; server.afterWrite = null }
            send()
            assertEquals("public=true name=Old songs=s1,s2 waiting=retry", result())
            server.readAnswer = null
            restart()
            send()
            assertEquals(listOf("updatePlaylist public=true", "createPlaylist songId=s2,s1"), server.writes)
            assertEquals("public=true name=Old songs=s2,s1 waiting=", result())
        }
    }

    /** The process ends while a write of the group is out. */
    @Test fun aSongChangeThatWasOutWhenTheProcessEndedIsNotRepeatedAndARenameIsCompared() {
        phone(Kind.AMPACHE, public = true) { server ->
            knows(true)
            add("s3")
            send()
            check(choose(false))
            endedWhileSending()
            send()
            send()
            assertEquals("public=true name=Old songs=s1,s2 waiting=conflict", result())
            assertEquals(emptyList<String>(), server.writes)
        }
        for (arrived in both) phone(Kind.AMPACHE, public = true) { server ->
            knows(true)
            rename("New")
            add("s3")
            send()
            check(choose(true))
            val row = rows().first()
            if (arrived) server.name = "New"
            endedWhileSending(row)
            send()
            assertEquals(if (arrived) "public=true name=New songs=s1,s2,s3 waiting=" else
                "public=true name=Old songs=s1,s2 waiting=uncertain,pending", result())
        }
    }

    /** A failed read, a sign-in. The choice stays and nothing is published. */
    @Test fun aReadThatFailsOrNeedsASignInWritesNothingAndKeepsTheChoice() {
        for (signIn in both) phone(Kind.AMPACHE, public = true) { server ->
            knows(true)
            rename("New")
            send()
            check(choose(false))
            server.readAnswer = { if (signIn) server.failure(40) else server.status(503) }
            send()
            assertEquals(listOf(if (signIn) "auth" else "retry"), states())
            assertEquals(emptyList<String>(), server.writes)
            server.readAnswer = null
            if (signIn) runBlocking { db.outboxDao().resumeAuthentication(VisibilityPhone.SERVER, now) }
            send()
            assertEquals("public=false name=New songs=s1,s2 waiting=", result())
        }
    }

    /** A timeout while no write has started is a failed read, not an unknown outcome. */
    @Test fun aReadThatTimesOutWritesNothingAndIsTriedAgain() {
        for (song in both) phone(Kind.AMPACHE, public = false) { server ->
            knows(false)
            if (song) add("s3") else rename("New")
            server.readAnswer = { MockResponse.Builder().socketPolicy(SocketPolicy.NoResponse).build() }
            now += 3_600_000L
            // Virtual time: the outbox's own limit of 110 s passes at once while the answer does not come.
            runTest { outbox.run(VisibilityPhone.SERVER) }
            assertEquals(listOf("retry"), states())
            assertEquals(emptyList<String>(), server.writes)
            server.readAnswer = null
            send()
            assertEquals(emptyList<String>(), states())
            assertEquals(1, server.writes.size)
        }
    }

    @Test fun aRefusedEditLosesItsChoiceAndRetryAsksAgain() = phone(Kind.AMPACHE, public = true) { server ->
        knows(true)
        rename("New")
        add("s3")
        send()
        check(choose(true))
        server.writeAnswer = { if ("songIdToAdd" in it) server.failure(50) else null }
        send()
        assertEquals("public=true name=New songs=s1,s2 waiting=refused", result())
        server.writeAnswer = null
        retry()
        send()
        assertEquals("public=true name=New songs=s1,s2 waiting=conflict_visibility", result())
        assertEquals(2, server.writes.size)
    }

    private fun VisibilityPhone.savedByAnEarlierVersion(kind: String, payload: String, state: String = "pending") =
        runBlocking {
            db.outboxDao().put(OutboxEntry(VisibilityPhone.SERVER, "op", "rev", kind,
                PlaylistMetadataOutbox.key(VisibilityPhone.ID), payload, 1L, 0L, 0, state))
        }

    private fun songChange(action: String, desired: List<String>, additions: List<String> = emptyList(), switch: Boolean = false) =
        LibraryJson.gson.toJson(PlaylistTracksIntent(VisibilityPhone.ID, action, listOf(Child("s1"), Child("s2")),
            desired.map(::Child), additions.map(::Child), makePublic = switch))

    /** Rows that were waiting before the update of the app. */
    @Test fun rowsSavedByAnEarlierVersionAreReadAndNeverPublishByThemselves() {
        for (kind in listOf(Kind.AMPACHE, Kind.NAVIDROME)) phone(kind, public = false) { server ->
            savedByAnEarlierVersion(PlaylistMetadataOutbox.KIND,
                """{"playlistId":"p","name":"New","preservePublic":true,"baseName":"Old","baseVisibility":true}""")
            send()
            assertEquals("$kind", listOf("updatePlaylist name=New"), server.writes)
            assertEquals("public=false name=New songs=s1,s2 waiting=", result())
        }
        // The switch without B: asked when the playlist is private, sent when it is public already.
        for (public in both) phone(Kind.NAVIDROME, public) { server ->
            savedByAnEarlierVersion(PlaylistMetadataOutbox.TRACKS,
                songChange("append", listOf("s1", "s2", "s3"), listOf("s3"), switch = true))
            send()
            assertEquals(if (public) "public=true name=Old songs=s1,s2,s3 waiting=" else
                "public=false name=Old songs=s1,s2 waiting=conflict_visibility", result())
            assertEquals(if (public) listOf("updatePlaylist songIdToAdd=s3") else emptyList<String>(), server.writes)
        }
        // A replacement that already waits: the visibility is not known until the read after the choice.
        phone(Kind.AMPACHE, public = true) { server ->
            savedByAnEarlierVersion(PlaylistMetadataOutbox.TRACKS, songChange("replace", listOf("s2", "s1")), "conflict_visibility")
            val before = question()!!
            assertNull(before.shown)
            assertEquals(PlaylistWritePolicy.SETS, before.policy)
            assertFalse(before.mayMakePrivate)
            check(choose(true))
            send()
            assertEquals("public=true name=Old songs=s1,s2 waiting=conflict_visibility", result())
            assertEquals(true, question()!!.shown)
            assertEquals(emptyList<String>(), server.writes)
            check(choose(true))
            send()
            assertEquals("public=true name=Old songs=s2,s1 waiting=", result())
        }
    }

    /** A server that is not identified and behaves like Ampache; answers that name no type. */
    @Test fun withoutATypeInTheAnswerNothingThatCouldPublishIsSentWithoutTheChoice() {
        phone(Kind.AMPACHE, public = false, storedType = null) { server ->
            server.sendsType = false
            knows(false)
            reorder("s2", "s1")
            send()
            assertEquals("public=false name=Old songs=s1,s2 waiting=conflict_visibility", result())
            assertEquals(emptyList<String>(), server.writes)
            assertEquals(PlaylistWritePolicy.UNKNOWN, question()!!.policy)
        }
        // Ampache stored, an answer without a type: a plain edit waits even when the playlist is private.
        phone(Kind.AMPACHE, public = false) { server ->
            server.sendsType = false
            knows(false)
            rename("New")
            send()
            assertEquals("public=false name=Old songs=s1,s2 waiting=conflict_visibility", result())
            assertEquals(PlaylistWritePolicy.SETS_UNPROVEN, question()!!.policy)
        }
        // Navidrome stored: a rename needs no read, a song is read first. Read as public, it waits for the choice, as on
        // any server that is not established; read as private or without the flag, it is sent without the visibility.
        for (chosen in listOf(true, false)) phone(Kind.NAVIDROME, public = true) { server ->
            server.sendsType = false
            knows(true)
            rename("New")
            add("s3")
            send()
            assertEquals(listOf("updatePlaylist name=New", "getPlaylist"), server.requests.toList())
            assertEquals("public=true name=New songs=s1,s2 waiting=conflict_visibility", result())
            assertEquals(PlaylistWritePolicy.UNKNOWN, question()!!.policy)
            assertEquals(PlaylistVisibilityReason.NOT_GUARANTEED, question()!!.reason)
            check(choose(chosen))
            send()
            // "Private" cannot be proved: Navidrome leaves the flag out of a private playlist, and no type says what that
            // means. It is not reported as done.
            assertEquals("public=$chosen name=New songs=s1,s2,s3 waiting=${if (chosen) "" else "uncertain"}", result())
        }
        phone(Kind.NAVIDROME, public = false) { server ->
            server.sendsType = false
            knows(false)
            rename("New")
            add("s3")
            send()
            assertEquals(listOf("updatePlaylist name=New", "getPlaylist", "updatePlaylist songIdToAdd=s3"),
                server.requests.toList())
            assertEquals("public=false name=New songs=s1,s2,s3 waiting=", result())
        }
    }

    @Test fun aChoiceMadeForAnotherServerOrAccountStateIsNotStored() = phone(Kind.AMPACHE, public = true) { server ->
        knows(true)
        rename("New")
        send()
        val epoch = changes.current(VisibilityPhone.SERVER)
        changes.changed(VisibilityPhone.SERVER)
        assertFalse(choose(true, epoch = epoch))
        assertEquals(listOf("conflict_visibility"), states())
        assertEquals(emptyList<String>(), server.writes)
    }

    /** A discarded edit leaves no write of the visibility of its own behind. */
    @Test fun discardingWhatTheChoiceWasForLeavesNoVisibilityWrite() {
        phone(Kind.AMPACHE, public = false) { server ->
            knows(false)
            reorder("s2", "s1")
            send()
            check(choose(true))
            discard(0)
            send()
            assertEquals(emptyList<String>(), server.writes)
            assertEquals("public=false name=Old songs=s1,s2 waiting=", result())
        }
        phone(Kind.AMPACHE, public = true) { server ->
            knows(true)
            rename("New")
            add("s3")
            send()
            check(choose(true))
            discard(1)
            discard(0)
            send()
            assertEquals(emptyList<String>(), server.writes)
            assertEquals("public=true name=Old songs=s1,s2 waiting=", result())
        }
    }

    /** The choice replaces B of the row, so what is behind it keeps the visibility the card showed once it is discarded. */
    @Test fun anEditBehindADiscardedChoiceKnowsTheVisibilityTheCardShowed() = phone(Kind.NAVIDROME, public = true) { server ->
        knows(true)
        visibility(true)
        server.public = false
        send()
        assertTrue(choose(false, checkNotNull(question()).token))
        visibility(true)
        discard(0)
        send()
        assertEquals("public=true name=Old songs=s1,s2 waiting=", result())
        assertEquals(listOf("updatePlaylist public=true"), server.writes)
    }

    /** The step before a replacement is refused, lost or interrupted. */
    @Test fun aStepThatDidNotSucceedIsNeverRepeatedByItself() {
        for (how in listOf("refused", "lost", "interrupted")) for (then in listOf("retry", "apply", "discard")) {
            // "Retry" is offered for a refused song change only.
            if (then == "retry" && how != "refused") continue
            phone(Kind.AMPACHE, public = false) { server ->
                knows(false)
                reorder("s2", "s1")
                send()
                check(choose(true))
                when (how) {
                    "refused" -> server.writeAnswer = { server.failure(50) }
                    "lost" -> server.writeAnswer = { server.noAnswer() }
                }
                if (how == "interrupted") endedWhileSending()
                send()
                send()
                val at = "$how then $then"
                assertEquals(at, listOf(if (how == "refused") "refused" else "conflict"), states())
                assertEquals(at, if (how == "interrupted") 0 else 1, server.writes.size)
                server.writeAnswer = null
                when (then) {
                    "retry" -> retry()
                    "apply" -> resolve(applyMine = true)
                    else -> resolve(applyMine = false)
                }
                send()
                assertEquals(at, false, server.public)
                assertEquals(at, listOf("s1", "s2"), server.songs.toList())
                assertEquals(at, if (then == "discard") emptyList() else listOf("conflict_visibility"), states())
                assertEquals(at, if (how == "interrupted") 0 else 1, server.writes.size)
            }
        }
    }

    @Test fun anEditChosenPrivateNeverPublishesAfterwards() {
        for (refused in both) phone(Kind.NAVIDROME, public = false) { server ->
            knows(true)
            add("s3", switch = true)
            send()
            check(choose(false))
            if (refused) server.writeAnswer = { server.failure(50) } else server.songs.add("x")
            send()
            assertEquals(listOf(if (refused) "refused" else "conflict"), states())
            server.writeAnswer = null
            resolve(applyMine = true)
            send()
            assertEquals(false, server.public)
            assertEquals(emptyList<String>(), states())
            assertTrue(server.writes.none { "public=true" in it })
        }
    }

    @Test fun anAnswerThatLeavesTheOutcomeOpenEndsTheChoice() {
        for (code in listOf(303, 502, 503, 504)) phone(Kind.AMPACHE, public = true) { server ->
            knows(true)
            add("s3")
            send()
            check(choose(true))
            server.writeAnswer = { server.status(code) }
            send()
            assertEquals("$code", listOf("retry"), states())
            server.writeAnswer = null
            send()
            assertEquals("$code", "public=true name=Old songs=s1,s2 waiting=conflict_visibility", result())
            assertEquals(1, server.writes.size)
        }
        // Retry of a rename whose outcome is unknown.
        phone(Kind.AMPACHE, public = true) { server ->
            knows(true)
            rename("New")
            send()
            check(choose(true))
            server.writeAnswer = { server.noAnswer() }
            send()
            assertEquals(listOf("uncertain"), states())
            server.writeAnswer = null
            retry()
            send()
            assertEquals("public=true name=Old songs=s1,s2 waiting=conflict_visibility", result())
            assertEquals(1, server.writes.size)
        }
    }

    /** A choice for a replacement that can no longer be applied writes no visibility. */
    @Test fun aReplacementThatCannotBeAppliedDoesNotMakeThePlaylistPublic() {
        phone(Kind.AMPACHE, public = false) { server ->
            knows(false)
            reorder("s2", "s1")
            send()
            check(choose(true))
            server.songs.add("x")
            send()
            assertEquals("public=false name=Old songs=s1,s2,x waiting=conflict", result())
            assertEquals(emptyList<String>(), server.writes)
        }
        // Empty, on a server that can no longer be shown to take an empty list.
        phone(Kind.AMPACHE, public = false) { server ->
            knows(false)
            reorder()
            send()
            check(choose(true))
            storeType("other")
            server.sendsType = false
            send()
            assertEquals("public=false name=Old songs=s1,s2 waiting=conflict_empty", result())
            assertEquals(emptyList<String>(), server.writes)
        }
    }

    /** A server that never sends the flag, and one that accepts `public` and ignores it. */
    @Test fun aServerThatSaysNothingOrIgnoresTheFieldIsNotAskedForEverAndNothingIsRepeated() {
        phone(Kind.AMPACHE, public = false) { server ->
            server.sendsFlag = false
            knows(null)
            rename("New")
            add("s3")
            reorder("s3", "s2", "s1")
            send()
            assertNull(question()!!.shown)
            check(choose(true))
            send()
            send()
            assertEquals("public=true name=New songs=s3,s2,s1 waiting=", result())
            assertEquals(3, server.writes.size)
        }
        phone(Kind.LMS, public = false) { server ->
            server.ignoresPublic = true
            knows(false)
            add("s3", switch = true)
            send()
            send()
            assertEquals(listOf("updatePlaylist public=true songIdToAdd=s3"), server.writes)
            assertEquals(emptyList<String>(), states())
        }
        phone(Kind.AMPACHE, public = false) { server ->
            server.ignoresPublic = true
            knows(false)
            reorder("s2", "s1")
            send()
            check(choose(true))
            send()
            send()
            assertEquals("public=false name=Old songs=s1,s2 waiting=conflict_visibility", result())
            assertEquals("the step is not repeated by itself", listOf("updatePlaylist public=true"), server.writes)
        }
    }

    /** An addition that adds nothing. */
    @Test fun anAdditionThatAddsNothingWritesOnlyWhatTheChoiceStillNeeds() {
        for (chosen in both) phone(Kind.AMPACHE, public = false) { server ->
            add("s1", switch = true, duplicates = false)
            send()
            assertEquals("public=false name=Old songs=s1,s2 waiting=conflict_visibility", result())
            check(choose(chosen))
            send()
            assertEquals(if (chosen) listOf("updatePlaylist public=true") else emptyList<String>(), server.writes)
            assertEquals("public=$chosen name=Old songs=s1,s2 waiting=", result())
        }
        phone(Kind.AMPACHE, public = true) { server ->
            rename("New")
            add("s1", duplicates = false)
            send()
            check(choose(false))
            send()
            assertEquals(listOf("updatePlaylist name=New"), server.writes)
            assertEquals("public=false name=New songs=s1,s2 waiting=", result())
        }
    }

    @Test fun aLostReplyToARenameIsNotConfirmedUnderAnotherVisibilityThanTheChosenOne() {
        phone(Kind.AMPACHE, public = true) { server ->
            knows(true)
            rename("New")
            send()
            check(choose(true))
            server.afterWrite = { server.public = false; server.afterWrite = null }
            server.replyAfterWrite = { server.noAnswer() }
            send()
            server.replyAfterWrite = null
            send()
            assertEquals("public=false name=New songs=s1,s2 waiting=conflict_visibility", result())
            assertEquals(false, question()!!.shown)
            assertEquals(1, server.writes.size)
        }
        // A rename that had no choice is compared by its name.
        phone(Kind.NAVIDROME, public = true) { server ->
            knows(true)
            rename("New")
            server.afterWrite = { server.public = false; server.afterWrite = null }
            server.replyAfterWrite = { server.noAnswer() }
            send()
            server.replyAfterWrite = null
            send()
            assertEquals("public=false name=New songs=s1,s2 waiting=", result())
            assertEquals(1, server.writes.size)
        }
    }

    /** Where the visibility stays, both choices are offered for a group with a new order. */
    @Test fun whereTheVisibilityStaysBothChoicesAreDeliveredWithANewOrder() {
        for (chosen in both) phone(Kind.NAVIDROME, public = false) { server ->
            knows(true)
            add("s3", switch = true)
            reorder("s3", "s2", "s1")
            send()
            val question = question()!!
            assertTrue(question.mayMakePrivate)
            assertEquals(PlaylistVisibilityReason.WOULD_PUBLISH, question.reason)
            assertEquals(2, question.changes)
            check(choose(chosen))
            send()
            assertEquals("public=$chosen name=Old songs=s3,s2,s1 waiting=", result())
        }
    }

    @Test fun askedTwiceInARowTheEditsStayTheSameRowsInTheSameOrder() = phone(Kind.AMPACHE, public = true) { server ->
        knows(true)
        rename("New")
        add("s3")
        send()
        val rows = rows().map { it.operationId to it.kind }
        repeat(2) {
            check(choose(true))
            server.public = !server.public
            send()
            assertEquals(rows, rows().map { it.operationId to it.kind })
            assertEquals(listOf("conflict_visibility", "pending"), states())
            assertEquals(2, question()!!.changes)
        }
        assertEquals(emptyList<String>(), server.writes)
        check(choose(true))
        send()
        assertEquals("public=true name=New songs=s1,s2,s3 waiting=", result())
    }

    /** The server's type is known at the question and another, or none, at delivery, and the reverse. */
    @Test fun thePolicyIsTheOneFoundAtDeliveryNotTheOneOfTheQuestion() {
        phone(Kind.AMPACHE, public = true) { server ->
            knows(true)
            rename("New")
            send()
            check(choose(false))
            server.kind = Kind.NAVIDROME
            storeType("navidrome")
            send()
            // The choice was made for every change: a write that names no visibility has not made the playlist private.
            assertEquals("public=true name=New songs=s1,s2 waiting=conflict_visibility", result())
            assertEquals(listOf("updatePlaylist name=New"), server.writes)
            check(choose(false))
            send()
            assertEquals("public=false name=New songs=s1,s2 waiting=", result())
            assertEquals(listOf("updatePlaylist name=New", "updatePlaylist public=false"), server.writes)
        }
        phone(Kind.AMPACHE, public = true) { server ->
            knows(true)
            rename("New")
            send()
            check(choose(true))
            server.sendsType = false
            send()
            assertEquals("public=true name=New songs=s1,s2 waiting=", result())
        }
        phone(Kind.AMPACHE, public = false, storedType = null) { server ->
            server.sendsType = false
            knows(false)
            reorder("s2", "s1")
            send()
            assertEquals(PlaylistWritePolicy.UNKNOWN, question()!!.policy)
            check(choose(true))
            server.sendsType = true
            storeType("ampache")
            send()
            assertEquals(listOf("updatePlaylist public=true", "createPlaylist songId=s2,s1"), server.writes)
            assertEquals("public=true name=Old songs=s2,s1 waiting=", result())
        }
        // Asked on Navidrome about an edit that names "public"; delivered to a server that sets the visibility.
        phone(Kind.NAVIDROME, public = false) { server ->
            knows(true)
            add("s3", switch = true)
            send()
            check(choose(false))
            server.kind = Kind.AMPACHE
            storeType("ampache")
            send()
            assertEquals("public=false name=Old songs=s1,s2,s3 waiting=", result())
        }
    }

    private fun VisibilityPhone.refresh(server: SimulatedPlaylistServer) {
        runBlocking {
            PlaylistCatalogueStore(db).replaceAll(VisibilityPhone.SERVER, listOf(Playlist(VisibilityPhone.ID, server.name)
                .apply { isUniversal = server.public; songCount = server.songs.size }))
        }
        PlaylistDetailStore(db).save(VisibilityPhone.SERVER, Playlist(VisibilityPhone.ID, server.name)
            .apply { isUniversal = server.public; songCount = server.songs.size }, server.songs.map(::Child))
        assertEquals("the page's name", "New", PlaylistMetadataOutbox.effectiveName(rows(), server.name))
    }

    /** A refresh of the list and of the page, also after a restart. */
    @Test fun aWaitingRenameKeepsItsNameAndAWaitingVisibilityIsNotShown() = phone(Kind.LMS, public = true) { server ->
        knows(false)
        renameAndSet("New", false)
        send()
        assertEquals(listOf("conflict_visibility"), states())
        assertEquals("New" to true, shownName() to shownVisibility())
        refresh(server)
        restart()
        refresh(server)
        assertEquals("New" to true, shownName() to shownVisibility())
        check(choose(false))
        assertEquals("New" to false, shownName() to shownVisibility())
        refresh(server)
        assertEquals("New" to false, shownName() to shownVisibility())
        send()
        assertEquals("public=false name=New songs=s1,s2 waiting=", result())
    }

    /**
     * A rename goes without a read before it, where the stored type keeps the visibility, only when it has no choice. Under a choice the policy is the one of the server
     * that answers now, whatever type is stored: here "navidrome" is stored and the server behaves as Ampache does.
     */
    @Test fun aRenameUnderAChoiceReadsFirstAlthoughTheStoredTypeKeepsTheVisibility() {
        for (sendsType in both) for (chosen in both) phone(Kind.AMPACHE, public = false, storedType = "navidrome") { server ->
            val at = "type in the answer=$sendsType chosen=$chosen"
            server.sendsType = sendsType
            knows(true)
            add("s3", switch = true)
            rename("New")
            send()
            assertEquals(at, 2, question()!!.changes)
            check(choose(chosen))
            server.requests.clear()
            send()
            assertEquals(at, "public=$chosen name=New songs=s1,s2,s3 waiting=", result())
            // "private" is left out only where the answer names Ampache.
            val named = if (chosen || !sendsType) " public=$chosen" else ""
            // Under "private" each write is followed by the read that proves it.
            val proof = "getPlaylist".takeIf { !chosen }
            assertEquals(at, listOfNotNull("getPlaylist", "updatePlaylist$named songIdToAdd=s3", proof,
                "getPlaylist", "updatePlaylist name=New$named", proof), server.requests.toList())
        }
    }

    /** Where the answer proves that the visibility stays, the rename under a choice is read once and sent without it. */
    @Test fun aRenameUnderAChoiceIsReadAndSentWithoutTheVisibilityWhereTheAnswerProvesItStays() {
        for (chosen in both) phone(Kind.NAVIDROME, public = false) { server ->
            knows(true)
            add("s3", switch = true)
            rename("New")
            send()
            check(choose(chosen))
            server.requests.clear()
            send()
            assertEquals("public=$chosen name=New songs=s1,s2,s3 waiting=", result())
            assertEquals(listOf("getPlaylist", "updatePlaylist${if (chosen) " public=true" else ""} songIdToAdd=s3",
                "getPlaylist", "updatePlaylist name=New"), server.requests.toList())
        }
    }

    /**
     * `public=false` is left out only where the answer just read names Ampache, which drops it. Here "ampache" is stored
     * and the server that answers keeps the visibility: left out, the playlist would stay public while the phone records
     * it as private.
     */
    @Test fun aRenameAndAnAddedSongChosenPrivateSayItWhereTheAnswerNamesNoType() =
        phone(Kind.LMS, public = true, storedType = "ampache") { server ->
            server.sendsType = false
            knows(true)
            rename("New")
            add("s3")
            send()
            assertEquals("public=true name=Old songs=s1,s2 waiting=conflict_visibility,pending", result())
            check(choose(false))
            server.requests.clear()
            send()
            assertEquals("public=false name=New songs=s1,s2,s3 waiting=", result())
            assertEquals(listOf("getPlaylist", "updatePlaylist name=New public=false", "getPlaylist",
                "getPlaylist", "updatePlaylist public=false songIdToAdd=s3", "getPlaylist"), server.requests.toList())
            assertEquals(false, shownVisibility())
        }

    /** The user's own change to "private", where the answers name Navidrome and where they name no type. */
    @Test fun aQueuedPrivateVisibilityIsSentWhereTheAnswerDoesNotProveThatItIsDropped() {
        for (sendsType in both) phone(Kind.LMS, public = true, storedType = "ampache") { server ->
            val at = "type in the answer=$sendsType"
            server.sendsType = sendsType
            knows(true)
            visibility(false)
            send()
            assertEquals(at, "public=false name=Old songs=s1,s2 waiting=", result())
            assertEquals(at, listOf("getPlaylist", "updatePlaylist public=false", "getPlaylist"), server.requests.toList())
            assertEquals(at, false, shownVisibility())
        }
    }

    /** A change that names "private" over a visibility the phone did not know, chosen, and an added song after it. */
    @Test fun aChosenPrivateVisibilityIsSentAndTheAddedSongAfterItIsNotAskedAbout() {
        for (sendsType in both) phone(Kind.LMS, public = true, storedType = "ampache") { server ->
            val at = "type in the answer=$sendsType"
            server.sendsType = sendsType
            knows(false)
            renameAndSet("New", false)
            add("s3")
            send()
            assertEquals(at, "public=true name=Old songs=s1,s2 waiting=conflict_visibility,pending", result())
            check(choose(false))
            server.requests.clear()
            send()
            assertEquals(at, "public=false name=New songs=s1,s2,s3 waiting=", result())
            // Where the answer proves that the visibility stays, the added song says nothing about it.
            val follower = "updatePlaylist${if (sendsType) "" else " public=false"} songIdToAdd=s3"
            assertEquals(at, listOfNotNull("getPlaylist", "updatePlaylist name=New public=false", "getPlaylist",
                "getPlaylist", follower, "getPlaylist".takeIf { !sendsType }), server.requests.toList())
            assertEquals(at, false, shownVisibility())
        }
    }

    @Test fun aScreenCanAskWhetherAChangeWillProbablyWait() {
        phone(Kind.AMPACHE, public = true) { _ ->
            knows(true)
            runBlocking {
                suspend fun waits(action: String, indices: List<Int> = emptyList(), switch: Boolean = false) =
                    outbox.willProbablyWait(VisibilityPhone.SERVER, VisibilityPhone.ID, action, indices, switch)
                assertTrue(waits("rename"))
                assertTrue(waits("append"))
                assertFalse(waits("append", switch = true))
                assertTrue(waits("replace"))
                assertTrue(waits("remove", listOf(0)))
            }
            knows(false)
            runBlocking {
                assertFalse(outbox.willProbablyWait(VisibilityPhone.SERVER, VisibilityPhone.ID, "rename"))
                assertTrue(outbox.willProbablyWait(VisibilityPhone.SERVER, VisibilityPhone.ID, "remove", listOf(0)))
                assertFalse(outbox.willProbablyWait(VisibilityPhone.SERVER, VisibilityPhone.ID, "remove", listOf(1)))
            }
        }
        phone(Kind.NAVIDROME, public = true) { _ ->
            knows(true)
            runBlocking { assertFalse(outbox.willProbablyWait(VisibilityPhone.SERVER, VisibilityPhone.ID, "replace")) }
        }
    }

    /** A server, the type stored for it, and whether its answers name it: none is one whose behaviour is established. */
    private enum class Unestablished(val kind: Kind, val stored: String?, val named: Boolean) {
        AMPACHE_UNNAMED(Kind.AMPACHE, null, false),
        OTHER_THAT_SETS(Kind.OTHER_SETTING, "another", true),
        OTHER_THAT_KEEPS(Kind.OTHER, "other", true),
    }

    private fun unestablished(setup: Unestablished, public: Boolean, block: VisibilityPhone.(SimulatedPlaylistServer) -> Unit) =
        phone(setup.kind, public, setup.stored) { server ->
            server.sendsType = setup.named
            block(server)
        }

    /** How the edit is sent the first time, again after a refusal by "Retry", or by "Apply my edit". */
    private enum class Path { FIRST, RETRY, APPLY_MY_EDIT }

    private fun VisibilityPhone.askOn(server: SimulatedPlaylistServer, path: Path) {
        if (path != Path.FIRST) {
            server.readAnswer = { server.failure(50) }
            server.writeAnswer = { server.failure(50) }
            send()
            assertEquals(listOf("refused"), states())
            server.readAnswer = null
            server.writeAnswer = null
            if (path == Path.RETRY) retry() else resolve(applyMine = true)
        }
        send()
    }

    @Test fun anEditOfAPublicPlaylistOnAServerThatIsNotEstablishedAsksAndEitherAnswerIsDelivered() {
        for (setup in Unestablished.entries) for (edit in listOf(Edit.RENAME, Edit.ADD, Edit.REMOVE))
            for (path in Path.entries) for (chosen in both) unestablished(setup, public = true) { server ->
                val at = "$setup $edit $path V=$chosen"
                knows(true)
                when (edit) {
                    Edit.RENAME -> rename("New")
                    Edit.ADD -> add("s3")
                    else -> remove(1)
                }
                askOn(server, path)
                assertEquals(at, "public=true name=Old songs=s1,s2 waiting=conflict_visibility", result())
                assertEquals(at, emptyList<String>(), server.writes)
                val question = question()!!
                assertEquals(at, PlaylistWritePolicy.UNKNOWN, question.policy)
                // "Apply my edit" writes a removal as the whole list, which may publish: only "public" is offered.
                val wholeList = edit == Edit.REMOVE && path == Path.APPLY_MY_EDIT
                assertEquals(at, if (wholeList) PlaylistVisibilityReason.WHOLE_LIST
                    else PlaylistVisibilityReason.NOT_GUARANTEED, question.reason)
                assertEquals(at, !wholeList, question.mayMakePrivate)
                if (wholeList && !chosen) {
                    assertFalse(at, choose(false))
                    return@unestablished
                }
                check(choose(chosen))
                send()
                val content = when (edit) {
                    Edit.RENAME -> "name=New songs=s1,s2"
                    Edit.ADD -> "name=Old songs=s1,s2,s3"
                    else -> "name=Old songs=s1"
                }
                assertEquals(at, "public=$chosen $content waiting=", result())
                assertEquals(at, 1, server.writes.size)
                if (!wholeList) assertTrue(at, " public=$chosen" in server.writes.single())
            }
    }

    @Test fun aPrivateOrUnstatedPlaylistOnAServerThatIsNotEstablishedIsWrittenWithoutTheVisibility() {
        for (setup in Unestablished.entries) for (stated in both) for (edit in listOf(Edit.RENAME, Edit.ADD, Edit.REMOVE))
            unestablished(setup, public = false) { server ->
                val at = "$setup stated=$stated $edit"
                server.sendsFlag = stated
                knows(false.takeIf { stated })
                when (edit) {
                    Edit.RENAME -> rename("New")
                    Edit.ADD -> add("s3")
                    else -> remove(1)
                }
                send()
                assertEquals(at, emptyList<String>(), states())
                assertFalse(at, server.public)
                assertEquals(at, 1, server.writes.size)
                assertFalse(at, "public=" in server.writes.single())
            }
    }

    @Test fun editsSavedTogetherOnAServerThatIsNotEstablishedAskOnceAndAreDeliveredInOrder() {
        for (setup in Unestablished.entries) for (chosen in both) unestablished(setup, public = true) { server ->
            val at = "$setup V=$chosen"
            knows(true)
            rename("New")
            add("s3")
            remove(1)
            send()
            assertEquals(at, "public=true name=Old songs=s1,s2 waiting=conflict_visibility,pending,pending", result())
            assertEquals(at, 3, question()!!.changes)
            check(choose(chosen))
            send()
            assertEquals(at, "public=$chosen name=New songs=s1,s3 waiting=", result())
            assertEquals(at, listOf("name=New", "songIdToAdd=s3", "songIndexToRemove=1"),
                server.writes.map { write -> write.split(" ").single { "=" in it && !it.startsWith("public=") } })
        }
    }

    /**
     * The removal of the first song where the answers name no type: a public playlist waits, whatever type is stored.
     * What the removal itself does afterwards on such an Ampache is not part of this test.
     */
    /** The ways an edit of a song added with the switch can be made again after it could not be delivered. */
    private enum class Again { RETRY_AFTER_A_REFUSAL, APPLY_AFTER_A_REFUSAL, APPLY_AFTER_CHANGED_SONGS }

    @Test fun aSongAddedWithTheSwitchAsksAgainAfterRetryOrApplyMyEdit() {
        // Nextcloud Music ignores the field, so there is nothing to ask there.
        for (kind in listOf(Kind.NAVIDROME, Kind.GONIC, Kind.LMS, Kind.AMPACHE)) for (again in Again.entries)
            for (chosen in both) phone(kind, public = true) { server ->
                val at = "$kind $again chosen=$chosen"
                knows(true)
                add("s3", switch = true)
                // Either another client changes the songs, or the server refuses the write.
                if (again == Again.APPLY_AFTER_CHANGED_SONGS) server.songs.add("x1")
                else server.writeAnswer = { server.failure(50) }
                send()
                assertEquals(at, if (again == Again.APPLY_AFTER_CHANGED_SONGS) listOf("conflict") else listOf("refused"), states())
                server.writeAnswer = null
                server.public = false // another client makes the playlist private
                server.requests.clear()

                if (again == Again.RETRY_AFTER_A_REFUSAL) retry() else resolve(applyMine = true)
                send()
                val songs = server.songs.joinToString(",")
                assertEquals(at, emptyList<String>(), server.writes)
                assertEquals(at, "public=false name=Old songs=$songs waiting=conflict_visibility", result())

                choose(chosen)
                send()
                assertEquals(at, "public=$chosen name=Old songs=$songs,s3 waiting=", result())
            }
    }

    @Test fun theRemovalOfTheFirstSongNeverMakesAPublicPlaylistPrivateByItself() {
        for (stored in listOf("navidrome", "gonic", "lms", "nextcloud music", null)) for (indices in listOf(listOf(0), listOf(0, 2)))
            for (afterAnAddition in both) for (refused in listOf("nothing", "read", "write"))
                phone(Kind.AMPACHE, public = true, storedType = stored) { server ->
                    val at = "$stored $indices afterAnAddition=$afterAnAddition refused=$refused"
                    server.sendsType = false
                    server.songs.add("s3")
                    knows(true, "s1", "s2", "s3")
                    if (afterAnAddition) add("s4")
                    runBlocking {
                        check(outbox.enqueueTracks(VisibilityPhone.SERVER, changes.current(VisibilityPhone.SERVER),
                            VisibilityPhone.ID, "remove", null, null, emptyList(), null, indices))
                    }
                    if (refused != "nothing") {
                        if (refused == "read") server.readAnswer = { server.failure(50) }
                        server.writeAnswer = { server.failure(50) }
                        send()
                        server.readAnswer = null
                        server.writeAnswer = null
                        // Where the edit asked, nothing was written and there is nothing to retry.
                        if (states().first() == "refused") retry()
                    }
                    send()
                    assertTrue(at, server.public)
                    assertEquals(at, listOf("s1", "s2", "s3"), server.songs.toList())
                    assertEquals(at, "conflict_visibility", states().first())
                    assertEquals(at, emptyList<String>(), server.writes)
                }
    }
}
