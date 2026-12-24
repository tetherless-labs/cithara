package com.gesaracino.cithara.service

import android.content.SharedPreferences
import android.os.Looper
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaBrowser
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.database.AppDatabase
import com.gesaracino.cithara.library.server.ActiveServer
import com.gesaracino.cithara.model.Queue
import com.gesaracino.cithara.repository.QueueRepository
import com.gesaracino.cithara.subsonic.models.Child
import com.gesaracino.cithara.testutil.library.LibraryWork
import com.gesaracino.cithara.ui.queue.upcomingStart
import com.google.common.util.concurrent.Futures
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.AdditionalAnswers
import org.mockito.Mockito
import org.robolectric.Shadows.shadowOf
import java.util.concurrent.ExecutorService
import java.util.concurrent.TimeUnit

/**
 * The queue screen shows the saved queue and edits by its row numbers. The player can hold another list (after Cast,
 * a renderer, or an earlier version that saved a repeated song once): an edit then changes the saved queue only, and never another
 * song of the player. Where both hold the same list, the edit changes both.
 *
 * The real [MediaManager] and [QueueRepository] on the app's database; the browser is a real ExoPlayer.
 */
@RunWith(AndroidJUnit4::class)
@UnstableApi
class QueueEditOnAnotherQueueTest {
    private val server = "srv"
    private lateinit var preferences: SharedPreferences
    private lateinit var player: ExoPlayer
    private lateinit var browser: MediaBrowser

    @Before
    fun setUp() {
        // Part of an edit runs off the test thread, so the active server is stored where the app reads it.
        preferences = activeServerPreferences()
        preferences.edit().putString("server_id", server).commit()
        player = ExoPlayer.Builder(ApplicationProvider.getApplicationContext()).build()
        browser = Mockito.mock(MediaBrowser::class.java, AdditionalAnswers.delegatesTo<MediaBrowser>(player))
    }

    @After
    fun tearDown() {
        player.release()
        preferences.edit().remove("server_id").commit()
        LibraryWork.end(server)
    }

    // The object that reads the active server outlives a test, with the preferences of the first one.
    private fun activeServerPreferences(): SharedPreferences {
        ActiveServer.current()
        val observer = ActiveServer::class.java.declaredMethods.first { it.name.contains("getObserver") }
            .apply { isAccessible = true }.invoke(ActiveServer)
        return observer.javaClass.declaredFields.first { SharedPreferences::class.java.isAssignableFrom(it.type) }
            .apply { isAccessible = true }.get(observer) as SharedPreferences
    }

    private fun <T> io(body: () -> T): T = runBlocking(Dispatchers.IO) { body() }

    private fun future() = Futures.immediateFuture(browser)

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun executor(owner: Class<*>, name: String) =
        owner.getDeclaredField(name).apply { isAccessible = true }.get(null) as ExecutorService

    /** Everything an edit leads to, off the main thread and back, has run. */
    private fun settle() {
        executor(MediaManager::class.java, "backgroundExecutor").submit {}.get(20, TimeUnit.SECONDS)
        idle()
        executor(QueueRepository::class.java, "dbExecutor").submit {}.get(20, TimeUnit.SECONDS)
    }

    private fun item(id: String) = MediaItem.Builder().setMediaId(id).setUri("file:///nonexistent/$id.mp3").build()

    private fun queues(saved: String, played: String, current: Int = 0) {
        io {
            AppDatabase.getInstance().queueDao().replaceQueue(server,
                saved.split(" ").mapIndexed { i, id -> Queue(id, i, 0, 0, null, server) })
        }
        player.setMediaItems(played.split(" ").map(::item), current, 0)
        idle()
    }

    /** The rows as the screen holds them. */
    private fun rows(): MutableList<Child> =
        io { AppDatabase.getInstance().queueDao().getAllSimple(server) }.toMutableList()

    private fun saved() = rows().joinToString(" ") { it.id }

    private fun played() = (0 until player.mediaItemCount).joinToString(" ") { player.getMediaItemAt(it).mediaId }

    private fun assertQueues(saved: String, played: String) {
        settle()
        assertEquals("saved queue", saved, saved())
        assertEquals("player", played, played())
    }

    private fun remove(row: Int) = MediaManager.remove(future(), rows(), row)

    private fun move(from: Int, to: Int) =
        MediaManager.swap(future(), rows().also { it.add(to, it.removeAt(from)) }, from, to)

    /** As the screen does it: the rows after the one that is marked as current. */
    private fun clearUpcoming(marked: Int) {
        val shown = rows()
        val start = upcomingStart(browser, shown, marked) ?: return
        MediaManager.removeRange(future(), shown, start, shown.size)
    }

    /** As [clearUpcoming], with the upcoming rows turned around in place of a random order. */
    private fun reverseUpcoming(marked: Int) {
        val shown = rows()
        val start = upcomingStart(browser, shown, marked) ?: return
        val order = shown.toMutableList().also { it.subList(start, it.size).reverse() }
        MediaManager.shuffle(future(), shown, order, start, shown.size - 1)
    }

    private val target = object : MediaManager.QueueTarget {
        override fun livePlayer() = player
        override fun requestPlayNextFixup(insertPos: Int, count: Int, targetCount: Int) = Unit
    }

    // ---- the two hold the same list

    @Test
    fun sameList_removeAndMove() {
        queues("A L M B", "A L M B", current = 1)
        remove(2)
        assertQueues("A L B", "A L B")
        move(0, 2)
        assertQueues("L B A", "L B A")
    }

    @Test
    fun sameList_theCurrentSongAndTheLastOneStay() {
        queues("A L", "A L", current = 1)
        remove(1)
        assertQueues("A L", "A L")
        remove(0)
        assertQueues("L", "L")
        remove(0)
        assertQueues("L", "L")
    }

    @Test
    fun sameList_clearAndShuffleUpcoming() {
        queues("A L M B", "A L M B", current = 1)
        reverseUpcoming(marked = 1)
        assertQueues("A L B M", "A L B M")
        clearUpcoming(marked = 1)
        assertQueues("A L", "A L")
    }

    @Test
    fun sameList_aPlayersIndexDeletesTheSameRows() {
        queues("A L M B", "A L M B", current = 2)
        MediaManager.removeRange(target, 0, 2)
        assertQueues("M B", "M B")
    }

    @Test
    fun sameListWithARepeatedSong_clearUpcomingKeepsTheEarlierEntry() {
        queues("A L A M", "A L A M", current = 1)
        clearUpcoming(marked = 1)
        assertQueues("A L", "A L")
    }

    @Test
    fun sameListWithARepeatedSong_theCurrentEntryIsTheOneThePlayerIsAt() {
        queues("L A L M", "L A L M", current = 2)
        clearUpcoming(marked = 0)
        assertQueues("L A L", "L A L")
    }

    @Test
    fun sameListWithARepeatedSong_removeAndMoveOneEntry() {
        queues("A L A M", "A L A M", current = 1)
        remove(2)
        assertQueues("A L M", "A L M")
    }

    // ---- the player holds a part of what the screen shows

    @Test
    fun otherList_removeARow() {
        queues("A L M B", "L M")
        remove(1)
        assertQueues("A M B", "L M")
    }

    @Test
    fun otherList_removeTheRowAtThePlayersCurrentIndex() {
        queues("A L M B", "L M")
        remove(0)
        assertQueues("L M B", "L M")
    }

    @Test
    fun otherList_move() {
        queues("A L M B", "L M")
        move(0, 1)
        assertQueues("L A M B", "L M")
    }

    @Test
    fun otherList_clearUpcomingKeepsTheCurrentSong() {
        queues("A L M B", "L M")
        clearUpcoming(marked = 1)
        assertQueues("A L", "L M")
    }

    @Test
    fun otherList_clearUpcomingTakesNothingFromALongerPlayer() {
        queues("A L M B", "L M X Y")
        clearUpcoming(marked = 1)
        assertQueues("A L", "L M X Y")
    }

    @Test
    fun otherList_shuffleUpcomingKeepsTheCurrentSong() {
        queues("A L M B", "L M")
        reverseUpcoming(marked = 1)
        assertQueues("A L B M", "L M")
    }

    @Test
    fun otherList_aPlayersIndexDeletesNoRow() {
        queues("A L M B", "L M", current = 1)
        MediaManager.removeRange(target, 0, 1)
        assertQueues("A L M B", "M")
    }

    @Test
    fun aRepeatedSongThatWasNotSaved_removeARow() {
        queues("A L M", "A L A M", current = 1)
        remove(2)
        assertQueues("A L", "A L A M")
    }

    @Test
    fun aRepeatedSongThatWasNotSaved_aPlayersIndexDeletesNoOtherRow() {
        queues("A L M", "A L A M", current = 1)
        MediaManager.removeRange(target, 2, 3)
        assertQueues("A L M", "A L M")
    }

    @Test
    fun theCurrentSongIsNotShown_upcomingIsRefused() {
        queues("A M B", "L M")
        clearUpcoming(marked = -1)
        reverseUpcoming(marked = -1)
        assertQueues("A M B", "L M")
    }

    @Test
    fun emptyPlayer_theSavedQueueIsEdited() {
        queues("A L M", "L")
        player.clearMediaItems(); idle()
        remove(1)
        assertQueues("A M", "")
    }

    // ---- songs added, and a removal undone

    /** As the screen does it: the rows it shows once the song has left, and the place it left from. */
    private fun removeAndUndo(row: Int, played: String? = null) {
        val removed = rows()[row]
        remove(row)
        settle()
        played?.let { assertEquals("player after the removal", it, played()) }
        MediaManager.undoRemoval(future(), rows(), listOf(removed), row, com.gesaracino.cithara.library.server.SignedInAccount.current())
    }

    @Test
    fun sameList_anUndoneRemovalReturnsToBoth() {
        queues("A L M", "A L M")
        removeAndUndo(1, played = "A M")
        assertQueues("A L M", "A L M")
        removeAndUndo(2, played = "A L")
        assertQueues("A L M", "A L M")
    }

    @Test
    fun otherList_anUndoneRemovalAddsNothingToAPlayerThatNeverLostTheSong() {
        queues("A L M B", "L M")
        removeAndUndo(2, played = "L M")
        assertQueues("A L M B", "L M")
    }

    @Test
    fun otherList_anUndoneRemovalAddsNothingToALongerPlayer() {
        queues("A L M B", "L M X Y")
        removeAndUndo(3, played = "L M X Y")
        assertQueues("A L M B", "L M X Y")
    }

    @Test
    fun otherList_anAddedSongGoesToTheEndOfBoth() {
        queues("A L M", "L M")
        MediaManager.enqueue(target, listOf(Child("X")), false)
        assertQueues("A L M X", "L M X")
    }

    @Test
    fun otherList_aSongToPlayNextFollowsTheCurrentSongInBoth() {
        queues("A L M", "L M")
        MediaManager.enqueue(target, listOf(Child("X")), true)
        assertQueues("A L X M", "L X M")
    }

    // ---- what the screen asks before it edits

    @Test
    fun removingGoesAheadExceptForTheCurrentAndTheLastEntry() {
        queues("A L M", "A L M", current = 1)
        assertTrue(MediaManager.canRemove(browser, rows(), 0))
        assertFalse(MediaManager.canRemove(browser, rows(), 1))
        queues("A L M", "L M")
        assertTrue("only the saved queue changes", MediaManager.canRemove(browser, rows(), 0))
        queues("L", "L")
        assertFalse(MediaManager.canRemove(browser, rows(), 0))
    }

    @Test
    fun upcomingStartsAfterTheCurrentSong() {
        queues("A L M B", "L M")
        assertEquals(2, upcomingStart(browser, rows(), 1))
        assertEquals("found by its id", 2, upcomingStart(browser, rows(), -1))
        player.clearMediaItems(); idle()
        assertEquals(2, upcomingStart(browser, rows(), 1))
        assertEquals(2, upcomingStart(null, rows(), 1))
        queues("A M", "L")
        assertNull(upcomingStart(browser, rows(), -1))
    }
}
