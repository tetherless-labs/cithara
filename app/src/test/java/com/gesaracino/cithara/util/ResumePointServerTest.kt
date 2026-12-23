package com.gesaracino.cithara.util

import android.content.SharedPreferences
import com.gesaracino.cithara.App
import com.gesaracino.cithara.library.server.ActiveServer
import com.google.gson.Gson
import com.gesaracino.cithara.repository.BookmarkRequestQueue
import com.gesaracino.cithara.repository.ResumeBookmarkSync
import com.gesaracino.cithara.library.remote.FakeLibraryApi
import com.gesaracino.cithara.library.remote.LibraryApi
import com.gesaracino.cithara.library.remote.LibraryRemoteDataSource
import com.gesaracino.cithara.library.remote.okApiResponse
import com.gesaracino.cithara.library.remote.successCall
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyString
import org.mockito.ArgumentMatchers.eq
import org.mockito.Mockito.mockStatic
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever

class ResumePointServerTest {
    private fun store(initial: String? = null, block: ((String) -> Unit, () -> String?) -> Unit) {
        val values = mutableMapOf<String, String?>().apply { put("resume_points", initial) }
        var server = "a"
        val editor = mock<SharedPreferences.Editor>()
        whenever(editor.putString(anyString(), any())).thenAnswer { values[it.getArgument(0)] = it.getArgument(1); editor }
        whenever(editor.commit()).thenReturn(true)
        val prefs = mock<SharedPreferences>()
        whenever(prefs.getString(anyString(), any())).thenAnswer { values[it.getArgument<String>(0)] ?: it.getArgument(1) }
        whenever(prefs.edit()).thenReturn(editor)
        val app = mock<App>()
        whenever(app.preferences).thenReturn(prefs)
        mockStatic(App::class.java).use { apps ->
            apps.`when`<App> { App.getInstance() }.thenReturn(app)
            mockStatic(ActiveServer::class.java).use { servers ->
                servers.`when`<String> { ActiveServer.current() }.thenAnswer { server }
                block({ server = it }, { values["resume_points"] })
            }
        }
    }

    private fun save(id: String, position: Long = 100L) =
        Preferences.saveResumePoint(id, position, null, null, null, null, null, "podcast", 0)!!
    private fun point(id: String, position: Long, timestamp: Long = 1) =
        Preferences.ResumePoint(id, position, null, null, null, null, null, "podcast", timestamp)

    @Test fun legacyGsonFieldsMigrateOnFirstReadToActiveServer() = store("""{"x":{"id":"x","position":123,"timestamp":3}}""") { switch, raw ->
        val legacy = Gson().fromJson("""{"id":"x","position":123,"timestamp":3}""", Preferences.ResumePoint::class.java)
        assertNull(legacy.serverId)
        assertFalse(legacy.pending)
        assertEquals(123, Preferences.getResumePoint("x"))
        assertTrue(raw()!!.contains("serverId"))
        switch("b")
        assertTrue(Preferences.getContinueListening().isEmpty())
        switch("a")
        assertEquals(123, Preferences.getResumePoint("x"))
    }

    @Test fun capturedServerReadDoesNotFollowTheCurrentlySelectedServer() = store { switch, _ ->
        save("a-episode", 100)
        switch("b")
        save("b-episode", 200)
        assertEquals(listOf("a-episode"), Preferences.getContinueListeningFor("a").map { it.id })
        assertEquals(listOf("b-episode"), Preferences.getContinueListeningFor("b").map { it.id })
        switch("a")
        assertEquals(listOf("b-episode"), Preferences.getContinueListeningFor("b").map { it.id })
    }

    @Test fun interruptedIdentityChangeRetainsOldPointsAndBlocksConcurrentSave() = store { _, _ ->
        val old = save("episode", 100)
        Preferences.beginResumeServerChange("a", "old-fingerprint")
        assertNull(Preferences.saveResumePoint("other", 50, null, null, null, null, null, "podcast", 0))
        // If the server-row change never committed, recovery keeps and imports the original point.
        val recovered = Preferences.recoverResumeServerChange("a", "old-fingerprint")
        assertEquals(old.uploadToken, recovered.single().uploadToken)
        Preferences.beginResumeServerChange("a", "old-fingerprint")
        // If it did commit before a crash, the old point cannot be imported to the new library.
        assertTrue(Preferences.recoverResumeServerChange("a", "new-fingerprint").isEmpty())
        assertEquals(0L, Preferences.getResumePoint("episode"))
        assertTrue(Preferences.getContinueListening().isEmpty())
        Preferences.mergeServerResumePoints("a", mapOf("episode" to point("episode", 300)))
        assertEquals(300L, Preferences.getResumePoint("episode"))
        assertNotNull(Preferences.saveResumePoint("other", 50, null, null, null, null, null, "podcast", 0))
    }

    // COR-42 (P3-I2-E-05): an edit that keeps the library keeps its saved and waiting positions.
    @Test fun anEditThatKeepsTheLibraryKeepsTheResumePointsUnderTheNewIdentity() = store { _, _ ->
        val waiting = save("episode", 100)
        val sent = save("other", 50)
        Preferences.recoverResumeServerChange("a", "old-fingerprint")
        Preferences.acknowledgeResumePoint("a", sent)

        Preferences.keepResumePointsAcrossEdit("a", "old-fingerprint", "new-fingerprint")

        val kept = Preferences.recoverResumeServerChange("a", "new-fingerprint")
        assertEquals("the waiting position is still there", waiting.uploadToken, kept.single().uploadToken)
        assertEquals(100L, Preferences.getResumePoint("episode"))
        assertEquals("so is the one already sent", 50L, Preferences.getResumePoint("other"))
    }

    @Test fun anEditThatKeepsTheLibraryLeavesAnotherIdentitysPointsAlone() = store { _, _ ->
        save("episode", 100)
        Preferences.recoverResumeServerChange("a", "someone-else")

        Preferences.keepResumePointsAcrossEdit("a", "old-fingerprint", "new-fingerprint")

        assertTrue(Preferences.recoverResumeServerChange("a", "someone-else").isNotEmpty())
        assertEquals(100L, Preferences.getResumePoint("episode"))
    }

    @Test fun legacyPendingPointWithoutTokenIsAssignedOnceForRecovery() = store(
        """{"legacy":{"id":"episode","position":123,"timestamp":3,"pending":true}}"""
    ) { _, _ ->
        val first = Preferences.recoverResumeServerChange("a", "fingerprint").single()
        assertNotNull(first.uploadToken)
        assertEquals(first.uploadToken, Preferences.recoverResumeServerChange("a", "fingerprint").single().uploadToken)
    }

    @Test fun completedPositionDoesNotClearANewerPendingSession() = store { _, _ ->
        val old = save("episode", 100)
        val newer = save("episode", 200)
        assertFalse(Preferences.clearCompletedResumePoint("a", "episode", "episode", old.uploadToken))
        assertEquals(200L, Preferences.getResumePoint("episode"))
        assertTrue(Preferences.clearCompletedResumePoint("a", "episode", "episode", newer.uploadToken))
        assertEquals(0L, Preferences.getResumePoint("episode"))
    }

    @Test fun acknowledgedMigrationIsNotReimportedAfterRestart() = store { _, _ ->
        save("episode", 100)
        val pending = Preferences.recoverResumeServerChange("a", "fingerprint").single()
        Preferences.acknowledgeResumePoint("a", pending)
        assertTrue(Preferences.recoverResumeServerChange("a", "fingerprint").isEmpty())
        assertEquals(100L, Preferences.getResumePoint("episode"))
    }

    @Test fun delayedCompletionDoesNotClearANewerAlreadyAcknowledgedPosition() = store { _, _ ->
        val old = save("episode", 100)
        val newer = save("episode", 200)
        Preferences.acknowledgeResumePoint("a", newer)
        Preferences.mergeServerResumePoints("a", mapOf("episode" to point("episode", 200, Long.MAX_VALUE)))
        assertFalse(Preferences.clearCompletedResumePoint("a", "episode", "episode", old.uploadToken))
        assertEquals(200L, Preferences.getResumePoint("episode"))
        assertFalse(Preferences.getContinueListening().single().pending)
    }

    @Test fun serverIdsIsolateCollisionsAndClear() = store { switch, _ ->
        save("same", 100)
        switch("b"); save("same", 200)
        assertEquals(200, Preferences.getResumePoint("same"))
        assertTrue(Preferences.clearResumePoint("same"))
        switch("a"); assertEquals(100, Preferences.getResumePoint("same"))
    }

    @Test fun authoritativeMergeRetainsPendingAndNewerAndRemovesAbsent() = store { _, _ ->
        val old = save("gone"); Preferences.acknowledgeResumePoint("a", old)
        val newer = save("newer", 200); Preferences.acknowledgeResumePoint("a", newer)
        val pending = save("pending", 300)
        val retry = Preferences.mergeServerResumePoints("a", mapOf("newer" to point("newer", 10), "remote" to point("remote", 400)))
        assertEquals(listOf(pending), retry)
        assertEquals(0, Preferences.getResumePoint("gone"))
        assertEquals(200, Preferences.getResumePoint("newer"))
        assertEquals(400, Preferences.getResumePoint("remote"))
        assertEquals(300, Preferences.getResumePoint("pending"))
    }

    @Test fun oldAcknowledgementCannotClearNewerOrOtherServer() = store { switch, _ ->
        val first = save("x", 100)
        val second = save("x", 200)
        switch("b"); val other = save("x", 300)
        Preferences.acknowledgeResumePoint("a", first)
        assertTrue(Preferences.getContinueListening().single().pending)
        Preferences.acknowledgeResumePoint("a", second)
        assertTrue(Preferences.getContinueListening().single().pending)
        Preferences.acknowledgeResumePoint("b", other)
        assertFalse(Preferences.getContinueListening().single().pending)
        switch("a"); assertFalse(Preferences.getContinueListening().single().pending)
    }

    @Test fun changeHookPreservesPendingAndOtherServer() = store { switch, _ ->
        val synced = save("synced"); Preferences.acknowledgeResumePoint("a", synced)
        save("pending")
        switch("b"); val other = save("other"); Preferences.acknowledgeResumePoint("b", other)
        val generation = Preferences.serverResumeGeneration("a")
        Preferences.clearServerSyncedResumePoints("a")
        assertNull(Preferences.mergeServerResumePointsIfCurrent("a", generation, mapOf("stale" to point("stale", 100))))
        assertEquals(100, Preferences.getResumePoint("other"))
        switch("a"); assertEquals(listOf("pending"), Preferences.getContinueListening().map { it.id })
    }
    @Test fun podcastAliasesConvergeForRemoteFirstAndLocalFirstAndCompletion() = store { _, _ ->
        val remote = point("stream", 500, Long.MAX_VALUE)
        Preferences.mergeServerResumePoints("a", mapOf("stream" to remote))
        val local = Preferences.saveResumePoint("episode", 700, null, null, null, null, null, "podcast", 0, "stream")!!
        assertEquals(listOf("episode"), Preferences.getContinueListening().map { it.id })
        Preferences.mergeServerResumePoints("a", mapOf("stream" to remote))
        assertEquals(listOf(local), Preferences.getContinueListening())
        assertTrue(Preferences.clearResumePointFor("a", "episode", "stream"))
        assertTrue(Preferences.getContinueListening().isEmpty())
        val localFirst = Preferences.saveResumePoint("episode", 800, null, null, null, null, null, "podcast", 0, "stream")!!
        Preferences.acknowledgeResumePoint("a", localFirst)
        Preferences.mergeServerResumePoints("a", mapOf("stream" to remote))
        assertEquals(listOf("episode"), Preferences.getContinueListening().map { it.id })
        assertTrue(Preferences.clearResumePointFor("a", "episode", "stream"))
        assertTrue(Preferences.getContinueListening().isEmpty())
    }

    @Test fun aReadFromBeforeASaveKeepsItsPointAndCompletionOrAnotherMergeCannotChangeTheStore() = store { _, _ ->
        val beforeSave = Preferences.serverResumeGeneration("a")
        val saved = save("new")
        // A save does not bump the generation: the read is merged, and the pending local point survives it.
        assertNotNull(Preferences.mergeServerResumePointsIfCurrent("a", beforeSave, emptyMap()))
        assertEquals(saved.position, Preferences.getResumePoint("new"))
        assertTrue(Preferences.getContinueListening().any { it.id == "new" && it.pending })
        // A server answer carrying an older position for the same point: the pending local value wins.
        assertNotNull(Preferences.mergeServerResumePointsIfCurrent("a", Preferences.serverResumeGeneration("a"),
            mapOf("new" to point("new", 1, saved.timestamp - 10_000))))
        assertEquals(saved.position, Preferences.getResumePoint("new"))
        assertTrue(Preferences.getContinueListening().any { it.id == "new" && it.pending })
        val beforeDelete = Preferences.serverResumeGeneration("a")
        val invalidation = Preferences.serverResumeInvalidation("a")
        Preferences.clearResumePointFor("a", "new", "new")
        assertNull(Preferences.mergeServerResumePointsIfCurrent("a", beforeDelete, mapOf("new" to point("new", 400))))
        assertNull(Preferences.mergeServerResumePointsIfValid("a", Preferences.serverResumeGeneration("a"), invalidation, mapOf("new" to point("new", 400))))
        val read1 = Preferences.serverResumeGeneration("a")
        val read2 = Preferences.serverResumeGeneration("a")
        assertNotNull(Preferences.mergeServerResumePointsIfCurrent("a", read2, mapOf("new" to point("new", 900))))
        assertNull(Preferences.mergeServerResumePointsIfCurrent("a", read1, emptyMap()))
        assertEquals(900, Preferences.getResumePoint("new"))
    }

    @Test fun aSaveThatSaysLessKeepsTheDetailsOfThePointItReplaces() = store { switch, _ ->
        fun details(point: Preferences.ResumePoint) =
            listOf(point.title, point.album, point.artist, point.albumId, point.coverArtId)
        fun saveSong(position: Long, title: String?, album: String?, artist: String?, albumId: String?, cover: String?) =
            Preferences.saveResumePoint("song", position, title, album, artist, albumId, cover, "music", 900_000)!!
        saveSong(100, "Song", "Album", "Artist", "al-1", "cover-1")

        val less = saveSong(200, "Renamed", null, null, null, null)
        assertEquals(listOf("Renamed", "Album", "Artist", "al-1", "cover-1"), details(less))
        assertEquals(200L, Preferences.getResumePoint("song"))

        val more = saveSong(300, null, "New album", "New artist", "al-2", "cover-2")
        assertEquals(listOf("Renamed", "New album", "New artist", "al-2", "cover-2"), details(more))

        // Another server's point of the same song is not taken over.
        switch("b")
        assertEquals(listOf(null, null, null, null, null), details(saveSong(400, null, null, null, null, null)))
    }

    @Test fun capAppliesIndependentlyToEachServer() = store { switch, _ ->
        repeat(201) { save("a-$it", it + 1L) }
        switch("b")
        repeat(201) { save("b-$it", it + 1L) }
        assertEquals(200, Preferences.getContinueListening().size)
        switch("a")
        assertEquals(200, Preferences.getContinueListening().size)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun completionInvalidatesGatedReadBeforeQueuedDelete() = store { _, _ ->
        runTest {
            val gate = CompletableDeferred<Unit>()
            val events = mutableListOf<String>()
            val queue = BookmarkRequestQueue(this)
            save("episode")
            queue.enqueue("a") {
                val generation = Preferences.serverResumeGeneration("a")
                events += "read-start"
                gate.await()
                Preferences.mergeServerResumePointsIfCurrent("a", generation, mapOf("episode" to point("episode", 900)))
                events += "read-finish"
            }
            runCurrent()
            Preferences.clearResumePointFor("a", "episode", "episode")
            queue.enqueue("a") { events += "delete" }
            gate.complete(Unit)
            runCurrent()
            assertEquals(listOf("read-start", "read-finish", "delete"), events)
            assertTrue(Preferences.getContinueListening().isEmpty())
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun queuedReadSubmittedBeforeCompletionDoesNotStartAfterTheClear() = store { _, _ ->
        runTest {
            val gate = CompletableDeferred<Unit>()
            val queue = BookmarkRequestQueue(this)
            var reads = 0
            val base = FakeLibraryApi(successCall(okApiResponse()))
            val api = object : LibraryApi by base {
                override fun bookmarks() = base.bookmarks().also { reads++ }
            }
            save("episode")
            queue.enqueue("a") { gate.await() }
            val generationAtSubmission = Preferences.serverResumeInvalidation("a")
            queue.enqueue("a") {
                if (Preferences.serverResumeInvalidation("a") == generationAtSubmission)
                    com.gesaracino.cithara.library.bookmark.BookmarkSynchronizer(
                        com.gesaracino.cithara.library.sync.SyncStateStore(com.gesaracino.cithara.library.fakes.FakeLibrarySyncStateDao()),
                        com.gesaracino.cithara.library.sync.SyncPolicy(), com.gesaracino.cithara.library.sync.SyncCoordinator(backgroundScope),
                        object : com.gesaracino.cithara.library.remote.LibraryRemoteProvider {
                            override suspend fun forServer(serverId: String) = LibraryRemoteDataSource(api)
                        },
                        object : com.gesaracino.cithara.library.sync.TransactionRunner {
                            override suspend fun <R> run(block: suspend () -> R): R = block()
                        },
                        com.gesaracino.cithara.library.sync.ServerChangeCounter(), { false }, { "a" }).sync("a", true)
            }
            Preferences.clearResumePointFor("a", "episode", "episode")
            queue.enqueue("a") { }
            gate.complete(Unit)
            runCurrent()
            assertEquals(0, reads)
            assertTrue(Preferences.getContinueListening().isEmpty())
        }
    }

}
