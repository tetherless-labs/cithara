package com.gesaracino.cithara.service

import android.content.SharedPreferences
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.library.LibraryGraph
import com.gesaracino.cithara.library.server.ActiveServer
import com.gesaracino.cithara.model.Queue
import com.gesaracino.cithara.repository.QueueRepository
import com.gesaracino.cithara.subsonic.models.Child
import com.gesaracino.cithara.util.Preferences
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.TimeUnit

/**
 * After a hand-back that left entries out, the phone's own saved queue is put around the current song, which plays on
 * untouched, and nothing changes when anything is no longer as the hand-back left it.
 *
 * The queue is read through [SavedQueueSource], here held back until the test releases it, so that "during the load"
 * is a fixed point and "nothing changed" is checked after the reading and its result have both run. A simulation
 * ([CastSessionHarness]): no Cast device.
 */
@RunWith(AndroidJUnit4::class)
@UnstableApi
class CastSavedQueueReturnTest : CastPartialQueueHarness() {
    private val saved = arrayOf("A", "L", "M", "B", "C")

    /** The saved queue's reader, stopped before it reads. */
    private inner class Reader(private val failure: Exception? = null) {
        val asked = CountDownLatch(1)
        private val go = CountDownLatch(1)

        fun install() {
            service.savedQueueSource = {
                SavedQueueSource(
                    isSignedIn = { true },
                    storedQueue = {
                        asked.countDown()
                        check(go.await(30, TimeUnit.SECONDS))
                        failure?.let { throw it }
                        // The queue of the server in use at the moment of reading, as the app's own reader does.
                        LibraryGraph.database.queueDao().getAllSimple(serverInUse).map { row -> stored(row) }
                    },
                    lastPlayed = { null },
                )
            }
        }

        fun awaitAsked() = assertTrue("the saved queue is asked for", asked.await(10, TimeUnit.SECONDS))

        /** Lets the reading finish, and everything it leads to. */
        fun release() {
            go.countDown()
            awaitReading()
        }
    }

    @Volatile
    private var serverInUse = server

    /** The thread that reads has finished what it was given, and what it posted has run. */
    private fun awaitReading() {
        val executor = field(BaseMediaService::class.java, "remapExecutor") as ExecutorService
        // A destroyed service takes no more work: the reading that was asked for still runs to its end.
        if (executor.isShutdown) assertTrue(executor.awaitTermination(20, TimeUnit.SECONDS))
        else executor.submit {}.get(20, TimeUnit.SECONDS)
        idle()
    }

    private fun stored(row: Queue): Child = Child(row.id).apply { title = row.id; duration = 200; type = "music" }

    /** The process starts again, the receiver plays [items] at [index], and the session ends with [reader] waiting. */
    private fun handBack(items: JSONArray, index: Int = 2, reader: Reader = Reader()): Reader {
        val two = rejoins(items, index, 120)
        pass(1)
        reader.install()
        two.end()
        return reader
    }

    private fun fiveSongs(): JSONArray {
        val items = sentItems(listOf(a, l, m, b, c), 2)
        savedQueue(*saved)
        return items
    }

    private fun uids(player: Player) = (0 until player.mediaItemCount).map {
        player.currentTimeline.getWindow(it, androidx.media3.common.Timeline.Window()).uid
    }

    /** What must not happen to the song that plays while the queue is put around it. */
    private class Interruptions : Player.Listener {
        val seen = mutableListOf<String>()
        override fun onPositionDiscontinuity(old: Player.PositionInfo, new: Player.PositionInfo, reason: Int) {
            if (old.windowUid != new.windowUid) seen += "moved to another entry, reason $reason"
        }
        override fun onPlaybackStateChanged(playbackState: Int) {
            if (playbackState == Player.STATE_IDLE) seen += "stopped"
        }
        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            seen += "playWhenReady $playWhenReady"
        }
    }

    @Test
    fun theSavedQueueReturnsAroundTheCurrentSong_whichPlaysOn() {
        val reader = handBack(fiveSongs())
        reader.awaitAsked()
        assertEquals("the hand-back does not wait for the saved queue", listOf("L", "M", "B"), ids(phone))
        val current = phone.currentMediaItem
        val uid = uids(phone)[1]
        val position = phone.currentPosition
        val rows = savedRows()
        pass(4) // what the hand-back itself still sends
        val before = everything()
        forgetRecords()
        val interruptions = Interruptions()
        phone.addListener(interruptions)

        reader.release()

        assertEquals(saved.toList(), ids(phone))
        assertEquals(2, phone.currentMediaItemIndex)
        assertSame("the same item", current, phone.currentMediaItem)
        assertEquals("the same entry", uid, uids(phone)[2])
        assertEquals(position, phone.currentPosition)
        assertTrue(phone.playWhenReady)
        assertEquals(emptyList<String>(), interruptions.seen)
        assertEquals("the saved queue is only read", rows, savedRows())
        pass(4)
        assertUnchanged(before)
        assertTrue((0 until phone.mediaItemCount).all { phone.getMediaItemAt(it).localConfiguration != null })
    }

    @Test
    fun theAppsOwnReaderIsUsedAsAtTheStart() {
        val items = fiveSongs()
        val two = rejoins(items, 2, 120)
        pass(1)
        // The reader runs off the test thread, where the active server is read from its own preferences.
        val preferences = activeServerPreferences()
        preferences.edit().putString("server_id", server).commit()
        try {
            two.end()
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20)
            while (phone.mediaItemCount != saved.size && System.nanoTime() < deadline) {
                idle()
                Thread.sleep(10)
            }
            assertEquals(saved.toList(), ids(phone))
            assertEquals("M", phone.currentMediaItem?.mediaId)
        } finally {
            preferences.edit().remove("server_id").commit()
        }
    }

    private fun activeServerPreferences(): SharedPreferences {
        activeServer.close()
        val observer = ActiveServer::class.java.declaredMethods.first { it.name.contains("getObserver") }
            .apply { isAccessible = true }.invoke(ActiveServer)
        activeServer = org.mockito.Mockito.mockStatic(ActiveServer::class.java)
        activeServer.`when`<String?> { ActiveServer.current() }.thenReturn(server)
        return observer.javaClass.declaredFields.first { SharedPreferences::class.java.isAssignableFrom(it.type) }
            .apply { isAccessible = true }.get(observer) as SharedPreferences
    }

    @Test
    fun aPausedSongStaysPaused() {
        val items = fiveSongs()
        newProcess()
        val two = resume()
        two.describes(items, 2, 120)
        two.status(JSONArray().put(items.getJSONObject(1)).put(items.getJSONObject(2)).put(items.getJSONObject(3)),
            0, 1, 120, 1, 0, ids = listOf(2, 3, 4), state = "PAUSED")
        pass(1)
        val reader = Reader().also { it.install() }
        two.end()
        reader.release()
        assertEquals(saved.toList(), ids(phone))
        assertEquals("M", phone.currentMediaItem?.mediaId)
        assertEquals(false, phone.playWhenReady)
    }

    @Test
    fun fourSongsWithTheFirstOnePlaying() {
        val items = sentItems(listOf(a, l, m, b), 0)
        savedQueue("A", "L", "M", "B")
        handBack(items, index = 0).release()
        assertEquals(listOf("A", "L", "M", "B"), ids(phone))
        assertEquals(0, phone.currentMediaItemIndex)
    }

    @Test
    fun aRepeatedSongStandsNextToTheSameNeighbours() {
        val items = sentItems(listOf(a, l, a, m, l), 2)
        // The saved queue of the phone holds the current song three times; the second stands among L and M.
        savedQueue("A", "B", "L", "A", "M", "A", "C")
        handBack(items).release()
        assertEquals(listOf("A", "B", "L", "A", "M", "A", "C"), ids(phone))
        assertEquals(3, phone.currentMediaItemIndex)
    }

    @Test
    fun aRepeatedSongWithNoSharedNeighbourStandsAtItsFirstPlace() {
        val items = sentItems(listOf(a, l, m, b, c), 2)
        savedQueue("A", "M", "C", "M", "L")
        handBack(items).release()
        assertEquals(listOf("A", "M", "C", "M", "L"), ids(phone))
        assertEquals(1, phone.currentMediaItemIndex)
    }

    @Test
    fun theNextSongByItselfDoesNotPreventIt() {
        val reader = handBack(fiveSongs())
        reader.awaitAsked()
        phone.seekToNextMediaItem(); idle()
        assertEquals("B", phone.currentMediaItem?.mediaId)
        reader.release()
        assertEquals(saved.toList(), ids(phone))
        assertEquals(3, phone.currentMediaItemIndex)
    }

    // ---- nothing changes when anything is no longer as the hand-back left it

    private fun assertQueueStays(reader: Reader = Reader(), items: JSONArray = fiveSongs(), meanwhile: () -> Unit) {
        handBack(items, reader = reader)
        reader.awaitAsked()
        meanwhile()
        idle()
        val before = ids(phone) to uids(phone)
        reader.release()
        assertEquals(before, ids(phone) to uids(phone))
    }

    @Test
    fun theSavedQueueWasChangedMeanwhile() {
        val writes = listOf<QueueRepository.() -> Unit>(
            { insert(Child("N"), false, 0) },
            { insertAll(listOf(Child("N")), false, 0) },
            { delete(0) },
            { deleteRange(0, listOf("A")) },
            { deleteAll() },
        )
        for (write in writes) {
            assertQueueStays {
                QueueRepository().write()
                settle()
            }
            assertEquals(listOf("L", "M", "B"), ids(phone))
        }
    }

    @Test
    fun aChangeAskedForBeforeTheReadingIsReadWithIt() {
        val items = fiveSongs()
        val two = rejoins(items, 2, 120)
        pass(1)
        val writing = CountDownLatch(1)
        val executor = QueueRepository::class.java.getDeclaredField("dbExecutor").apply { isAccessible = true }.get(null) as ExecutorService
        executor.execute { writing.await(30, TimeUnit.SECONDS) }
        QueueRepository().deleteRange(0, listOf("A"))
        var read = CountDownLatch(1)
        service.savedQueueSource = {
            SavedQueueSource(isSignedIn = { true }, lastPlayed = { null }, storedQueue = {
                LibraryGraph.database.queueDao().getAllSimple(server).map { stored(it) }.also { read.countDown() }
            })
        }
        two.end()
        // Not before the change that waits has run: what a reading without that rule would have done by now.
        assertEquals(false, read.await(1, TimeUnit.SECONDS))
        writing.countDown()
        awaitReading()
        assertEquals(listOf("L", "M", "B", "C"), ids(phone))
    }

    @Test
    fun anotherQueueWasStarted_alsoWithTheSameSongs() {
        assertQueueStays {
            phone.setMediaItems((0 until phone.mediaItemCount).map { phone.getMediaItemAt(it) }, 1, 0)
        }
    }

    @Test
    fun aSongWasMovedMeanwhile() {
        assertQueueStays { phone.moveMediaItem(0, 2) }
    }

    @Test
    fun theServerWasSwitched() {
        assertQueueStays {
            serverInUse = "other"
            use(Account.OTHER_SERVER)
            settle()
        }
    }

    @Test
    fun theAccountOfTheServerEntryWasEdited() {
        assertQueueStays {
            use(Account.USER_EDITED_IN_PLACE)
            settle()
        }
    }

    @Test
    fun anotherSessionStarted_thenEnded() {
        val reader = handBack(fiveSongs())
        reader.awaitAsked()
        startSession()
        assertEquals(0, phone.mediaItemCount)
        reader.release()
        assertEquals("the phone's player is not the session's", 0, phone.mediaItemCount)
    }

    // No sequence of the app changes only the name of the hand-over, or only the session's player, without also
    // changing the entries: each rule is checked by changing that one fact in place.

    // The playing item then carries an earlier name and is held, which the restoration checks too: this does not tell
    // the two checks apart.
    @Test
    fun theHandOverNameIsAnotherOne() {
        assertQueueStays {
            BaseMediaService::class.java.getDeclaredField("handOverName").apply { isAccessible = true }
                .set(service, HandOverName.random(com.gesaracino.cithara.library.server.SignedInAccount.current()))
        }
    }

    @Test
    fun thePlayerIsNoLongerTheSessions() {
        val current = BaseMediaService::class.java.getDeclaredField("currentPlayer").apply { isAccessible = true }
        try {
            assertQueueStays { current.set(service, cast) }
        } finally {
            current.set(service, phone)
        }
    }

    @Test
    fun theServiceWasDestroyed() {
        assertQueueStays { controllers.last().destroy() }
    }

    @Test
    fun theSongThatPlaysNowIsNotSaved() {
        val items = sentItems(listOf(a, l, m, b, c), 2)
        savedQueue("A", "L", "M", "C")
        assertQueueStays(items = items) { phone.seekToNextMediaItem() }
    }

    @Test
    fun theSongThatPlaysNowCannotBeVerified() {
        val items = fiveSongs()
        items.getJSONObject(3).getJSONObject("media").getJSONObject("customData").remove("cithara")
        assertQueueStays(items = items) { phone.seekToNextMediaItem() }
    }

    @Test
    fun theSavedQueueIsEmpty() {
        val items = fiveSongs()
        savedQueue()
        assertQueueStays(items = items) {}
        assertEquals(listOf("L", "M", "B"), ids(phone))
    }

    @Test
    fun theCurrentSongWasNotSaved_evenIfTheNextOneIs() {
        val items = fiveSongs()
        savedQueue("A", "L", "B", "C")
        assertQueueStays(items = items) { phone.seekToNextMediaItem() }
        assertEquals(listOf("L", "M", "B"), ids(phone))
    }

    @Test
    fun theSavedQueueCannotBeRead() {
        assertQueueStays(reader = Reader(IllegalStateException("unreadable"))) {}
        assertEquals(listOf("L", "M", "B"), ids(phone))
    }

    // ---- not asked for at all

    private fun assertNotAskedFor(items: JSONArray, index: Int = 2, seen: () -> Unit) {
        val reader = handBack(items, index)
        reader.release()
        assertEquals("the saved queue is not asked for", 1L, reader.asked.count)
        seen()
    }

    @Test
    fun aQueueOfAnotherAccountWithTheSameSongIds() {
        val items = fiveSongs()
        use(Account.USER_EDITED_IN_PLACE)
        savedQueue(*saved)
        val rows = savedRows()
        assertNotAskedFor(items) {
            assertEquals(listOf("L", "M", "B"), ids(phone))
            assertEquals(rows, savedRows())
        }
    }

    @Test
    fun aQueueOfAnotherPhone() {
        assertNotAskedFor(unverified(fiveSongs())) { assertEquals(listOf("L", "M", "B"), ids(phone)) }
    }

    @Test
    fun aCompleteQueue() {
        val items = sentItems(listOf(a, l, m), 1)
        savedQueue(*saved)
        assertNotAskedFor(items, index = 1) { assertEquals(listOf("A", "L", "M"), ids(phone)) }
    }

    @Test
    fun theCurrentSongUnknown() {
        savedQueue(*saved)
        newProcess()
        val reader = Reader().also { it.install() }
        service.setPlayer(Receiver(listOf(a, null, m), current = 1), phone); idle()
        reader.release()
        assertNotEquals("the saved queue is not asked for", 0L, reader.asked.count)
        assertEquals(listOf("A", "M"), ids(phone))
    }

    @Test
    fun aHandOverToAnotherPlayerThanThePhones() {
        val items = fiveSongs()
        val two = rejoins(items, 2, 120)
        pass(1)
        val reader = Reader().also { it.install() }
        val renderer = ExoPlayer.Builder(ApplicationProvider.getApplicationContext()).build()
        service.setPlayer(cast, renderer); idle()
        reader.release()
        assertNotEquals("the saved queue is not asked for", 0L, reader.asked.count)
        assertEquals(listOf("L", "M", "B"), ids(renderer))
        service.setPlayer(renderer, phone); idle()
        renderer.release()
    }
}
