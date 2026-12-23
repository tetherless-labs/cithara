package com.gesaracino.cithara.service

import androidx.media3.common.util.UnstableApi
import com.gesaracino.cithara.library.bookmark.BookmarkDeletionOutbox
import com.gesaracino.cithara.library.bookmark.BookmarkPositionOutbox
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner

/**
 * A Cast session is lost while the receiver plays on, the account in use may change, and Cast comes back: the queue the
 * receiver still plays is recorded for the account it was cast for and for no other.
 *
 * A simulation: the real service, Media3's real [androidx.media3.cast.CastPlayer] and Google's real client classes,
 * with the receiver's JSON answers made up ([CastSessionHarness]). No Cast device. Where the service is made again it
 * is in the same process: a service recreation, not a restart of the app.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@UnstableApi
class CastAccountIsolationTest(
    private val account: Account,
    private val memory: Memory,
    private val loss: Loss,
    private val queue: PhoneQueue,
) : CastAccountHarness() {
    /** What Media3 remembers of the queue when Cast comes back. */
    enum class Memory { QUEUE_HANDED_OVER, QUEUE_CHOSEN_WHILE_CASTING, NOTHING_SERVICE_RECREATED }

    enum class Loss { SUSPENDED_AND_RESUMED, ENDED_AND_NEW_SESSION }

    /** What the phone holds when Cast comes back: nothing, or the account's own queue, which repeats song L. */
    enum class PhoneQueue { EMPTY, OWN_WITH_L }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}, {1}, {2}, phone queue {3}")
        fun cases(): List<Array<Any>> = Account.entries.flatMap { a ->
            Memory.entries.flatMap { m ->
                Loss.entries.flatMap { l -> PhoneQueue.entries.map { q -> arrayOf<Any>(a, m, l, q) } }
            }
        }
    }

    private fun comeBack() = if (loss == Loss.SUSPENDED_AND_RESUMED) resume() else startSession()

    @Test
    fun theQueueTheReceiverStillPlays_isRecordedOnlyForTheAccountItWasCastFor() {
        val one = firstSession()
        var receiver = firstItems
        var firstId = 1
        var mediaSession = 1
        if (memory == Memory.QUEUE_CHOSEN_WHILE_CASTING) {
            // Another queue first: when items leave the receiver's queue, Media3 also forgets a newer one sent under
            // the same content id, so the same songs chosen straight away would not be remembered.
            session().setMediaItems(listOf(n), 0, 0); idle()
            one.shows(loadedItems(), 4, 0, 1, 2, "LOAD")
            session().setMediaItems(listOf(a, l, m), 1, 100_000); idle()
            receiver = loadedItems()
            firstId = 5
            mediaSession = 3
            one.shows(receiver, firstId, 1, 100, mediaSession, "LOAD")
            pass(5)
        }
        if (loss == Loss.SUSPENDED_AND_RESUMED) one.lose() else one.end()
        session().pause(); idle()
        val recreated = memory == Memory.NOTHING_SERVICE_RECREATED
        if (recreated) controllers.last().destroy()
        settle()
        use(account)
        if (recreated) startApp()
        val own = queue == PhoneQueue.OWN_WITH_L
        if (own) session().setMediaItems(listOf(l, n), 0, 1_000) else session().clearMediaItems()
        idle()
        seedOwnState()
        forget(); queueSavesSent.clear()

        val records = own || account.theSameOne
        val of = account.id
        val next = if (own) "N" else "M"
        val before = everything()

        // Cast comes back: the receiver answers with the queue it still plays, then with what the phone sent, if anything.
        var two = comeBack()
        two.shows(receiver, firstId, 1, 500, mediaSession, "GET_STATUS")
        // With nothing loaded since, the case is the one it names: Media3 gives back the app's own item, data and all.
        if (!own && memory != Memory.NOTHING_SERVICE_RECREATED) assertNotNull(cast.currentMediaItem?.mediaMetadata?.extras)
        var items = receiver
        var current = 1
        if (own) {
            items = loadedItems()
            firstId = 10
            current = 0
            mediaSession = 9
            two.shows(items, firstId, current, 1, mediaSession, "LOAD")
        }
        pass(40)
        two.status(items, firstId, current, 560, mediaSession, state = "PAUSED")
        pass(60)
        if (records) {
            assertEquals("Cast, position of L", 560_000L, position(of, "L"))
            assertEquals("Cast, queue row of L", 560_000L, queueRow(of, "L").playingChanged)
            assertEquals(BookmarkPositionOutbox.KIND, bookmarkKind(of, "L"))
            assertEquals(listOf("L"), historyPlaysOf(of)) // the seeded one only
            assertTrue("saved queue $queueSavesSent", "$of:L" in queueSavesSent)
        } else assertUnchanged(before, "on Cast")

        // The receiver goes on to the next song.
        two.status(items, firstId, current + 1, 0, mediaSession)
        pass(5)
        two.status(items, firstId, current + 1, 300, mediaSession, state = "PAUSED")
        pass(60)
        if (records) {
            assertEquals("plays reported", listOf("L"), playsReported(of, atLeast = 1))
            assertEquals(listOf("L", "L"), historyPlaysOf(of))
            assertEquals(listOf(row("L")), historyRows(of))
            assertEquals(BookmarkDeletionOutbox.KIND, bookmarkKind(of, "L"))
            assertTrue("last played of $next", queueRow(of, next).lastPlay > 0)
            assertEquals("position of $next", 300_000L, position(of, next))
        } else assertUnchanged(before, "at the next song")

        // Back on the phone.
        if (loss == Loss.SUSPENDED_AND_RESUMED) two.lose() else two.end()
        assertEquals(next, phone.currentMediaItem?.mediaId)
        phonePausesAt(700_000)
        pass(60)
        if (records) assertEquals("phone, position of $next", 700_000L, position(of, next))
        else assertUnchanged(before, "on the phone")
        session().seekToPreviousMediaItem(); idle()
        assertEquals("L", phone.currentMediaItem?.mediaId)
        if (!records) assertUnchanged(before, "on the phone, the song before")

        // And to Cast again: the phone's queue is handed over.
        two = comeBack()
        val again = loadedItems()
        two.shows(again, 20, current, 40, 11, "LOAD")
        pass(5)
        two.status(again, 20, current, 90, 11, state = "PAUSED")
        pass(60)
        if (records) {
            assertEquals("Cast again, position of L", 90_000L, position(of, "L"))
            assertEquals(BookmarkPositionOutbox.KIND, bookmarkKind(of, "L"))
            assertTrue("saved queue $queueSavesSent", queueSavesSent.all { it.startsWith("$of:") })
        } else assertUnchanged(before, "Cast again")

        // The other server entry's state is as it was, whatever this account recorded.
        if (of == "other") assertEquals(before.substringBefore("[other]"), everything().substringBefore("[other]"))
    }
}
