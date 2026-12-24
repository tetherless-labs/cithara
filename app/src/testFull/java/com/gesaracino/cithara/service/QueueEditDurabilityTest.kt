@file:kotlin.OptIn(okhttp3.ExperimentalOkHttpApi::class)

package com.gesaracino.cithara.service

import android.content.SharedPreferences
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaBrowser
import androidx.media3.session.MediaController
import androidx.media3.session.MediaSession
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.App
import com.gesaracino.cithara.lan.LanReceiverService
import com.gesaracino.cithara.lan.LanWire
import com.gesaracino.cithara.library.LibraryGraph
import com.gesaracino.cithara.library.LibraryRuntime
import com.gesaracino.cithara.library.queue.QueueSnapshotOutbox
import com.gesaracino.cithara.library.server.ActiveServer
import com.gesaracino.cithara.library.server.SignedInAccount
import com.gesaracino.cithara.model.Queue
import com.gesaracino.cithara.model.Server
import com.gesaracino.cithara.repository.QueueRepository
import com.gesaracino.cithara.subsonic.models.Child
import com.gesaracino.cithara.subsonic.models.PodcastEpisode
import com.gesaracino.cithara.util.Preferences
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.AdditionalAnswers
import org.mockito.Mockito
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.TimeUnit

/**
 * An edit of the queue is saved together with what the server is to be told: the saved rows, the outbox entry and,
 * once it is sent, the server's play queue agree, and a song that is in the queue twice stays in it twice.
 *
 * The real playback service, [MediaManager], [QueueRepository], database and outbox; the server is a fake that keeps one
 * play queue. No playback: the player is told what a real one would report.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [33])
@OptIn(UnstableApi::class)
class QueueEditDurabilityTest : CastSessionHarness() {
    // Left running after the test: a send still under way would otherwise find it gone and leave the process offline.
    private val fake = FakeQueueServer()
    private var screen: MediaController? = null

    @Before
    fun realServer() {
        // Part of the work runs off the test thread, which reads the stored preference; the harness mocks it here only.
        activeServerPreferences().edit().putString("server_id", server).commit()
        Preferences.setServerId(server)
        io { LibraryGraph.database.serverDao().update(Server(server, server, "user", "secret", fake.address, 0, false, null)) }
        Preferences.setPassword("secret")
        signIn(fake.address, "user")
        syncQueue(true)
        keepQueueTimes = true
    }

    // The object that reads the active server outlives a test, with the preferences of the first one.
    @After
    fun forgetStoredServer() {
        activeServerPreferences().edit().remove("server_id").commit()
    }

    // ---- each edit, while paused

    @Test
    fun aSongAddedWhilePaused_reachesTheServer() {
        playThenPause()
        MediaManager.enqueue(service, listOf(child("N")), false)
        assertQueue("A L M N", "L", 30_000)
    }

    @Test
    fun aSongAddedNext_standsAfterTheCurrentOne() {
        playThenPause()
        MediaManager.enqueue(service, listOf(child("N")), true)
        assertQueue("A L N M", "L", 30_000)
    }

    @Test
    fun aRemovedSongIsGoneFromTheServer() {
        playThenPause()
        MediaManager.remove(browser(), rows(), 0)
        assertQueue("L M", "L", 30_000)
    }

    @Test
    fun aMovedSongKeepsTheSongAndPositionToComeBackTo() {
        playThenPause()
        MediaManager.swap(browser(), rows().also { it.add(0, it.removeAt(2)) }, 2, 0)
        assertQueue("M A L", "L", 30_000)
    }

    @Test
    fun theUpcomingSongsShuffledAreSaved() {
        playThenPause()
        MediaManager.enqueue(service, listOf(child("N")), false)
        settle()
        val shown = rows()
        val turned = shown.toMutableList().also { java.util.Collections.swap(it, 2, 3) }
        MediaManager.shuffle(browser(), shown, turned, 2, 3)
        assertQueue("A L N M", "L", 30_000)
    }

    @Test
    fun theUpcomingSongsClearedAreGone() {
        playThenPause()
        MediaManager.removeRange(browser(), rows(), 2, 3)
        assertQueue("A L", "L", 30_000)
    }

    @Test
    fun aRemovalUndoneIsSavedAgain() {
        playThenPause()
        val removed = rows()[2]
        MediaManager.remove(browser(), rows(), 2)
        settle()
        MediaManager.insert(browser(), listOf(removed), 2)
        assertQueue("A L M", "L", 30_000)
    }

    @Test
    fun theCurrentSongRemoved_theNextOneStartsFromTheBeginning() {
        playThenPause()
        MediaManager.removeRange(service, 1, 2)
        assertQueue("A M", "M", 0)
    }

    /** "position" is optional in the answer, and some servers leave it out when it is 0. */
    @Test
    fun aServerThatLeavesAPositionOfZeroOut_getsTheNextEditToo() {
        fake.leavesZeroOut = true
        playThenPause()
        MediaManager.removeRange(service, 1, 2)
        assertQueue("A M", "M", 0)
        MediaManager.enqueue(service, listOf(child("N")), false)
        assertQueue("A M N", "M", 0)
    }

    @Test
    fun theLastSongRemovedWhileCurrent_theOneBeforeStartsFromTheBeginning() {
        playThenPause(at = 2)
        MediaManager.removeRange(service, 2, 3)
        assertQueue("A L", "L", 0)
    }

    @Test
    fun aNewQueueStartsAtItsChosenSongAndPosition() {
        playThenPause()
        val sent = fake.saves.size
        MediaManager.startQueue(browser(), listOf(child("N"), child("O"), child("P")), 1, 4_000)
        assertQueue("N O P", "O", 4_000)
        assertEquals("states sent for the new queue", 1, fake.saves.size - sent)
        assertEquals(listOf(0L, 4_000L, 0L), positions())
    }

    @Test
    fun manyEditsInARowAreSentOnce() {
        playThenPause()
        val before = fake.saves.size
        MediaManager.enqueue(service, listOf(child("N")), false)
        MediaManager.enqueue(service, listOf(child("O")), false)
        settle() // the screen shows the rows as they are
        MediaManager.remove(browser(), rows(), 0)
        assertQueue("L M N O", "L", 30_000)
        assertEquals("saves sent for the three edits", 1, fake.saves.size - before)
    }

    @Test
    fun anEditWhilePlayingIsFollowedByThePositionOfThePlayer() {
        playThenPause()
        phone.playWhenReady = true; idle(); phoneReports().onIsPlayingChanged(true); pass(3)
        phone.seekTo(1, 90_000); idle(); pass(3)
        await("the save that follows the seek") { idle(); fake.queue.position!!.toLong() >= 90_000 }
        // The saved row still holds the position of the pause, which is older.
        MediaManager.enqueue(service, listOf(child("N")), false)
        settle()
        waitSeconds(5)
        await("the edited queue; the server holds ${fake.ids()}") { fake.ids() == "A L M N" }
        assertEquals("L", fake.queue.current)
        assertTrue("the position of the player, not ${fake.queue.position}", fake.queue.position!!.toLong() >= 90_000)
    }

    // ---- without the screen, after a restart, without the server

    @Test
    fun anEditAfterARestartBeforeAnythingPlays_reachesTheServer() {
        playThenPause()
        restart()
        MediaManager.enqueue(service, listOf(child("N")), false)
        assertQueue("A L M N", "L", 30_000)
    }

    @Test
    fun anEditWithoutTheServerWaits_andGoesOutWhenItAnswersAgain() {
        playThenPause()
        fake.down = true
        MediaManager.enqueue(service, listOf(child("N")), false)
        settle()
        assertEquals("A L M N", waiting())
        waitSeconds(5)
        assertEquals("A L M N", waiting())
        assertEquals("A L M", fake.ids())
        fake.down = false
        LibraryRuntime.deliverNow()
        awaitServer("A L M N")
    }

    @Test
    fun aPlaybackSaveAskedForBeforeAnEditNeverReplacesIt() {
        playThenPause()
        // Whatever a save leaves to run later is held back, so that the edit happens before it.
        val hold = CountDownLatch(1)
        val held = List(Runtime.getRuntime().availableProcessors() + 1) {
            kotlinx.coroutines.CoroutineScope(Dispatchers.Default).launch { hold.await(30, TimeUnit.SECONDS) }
        }
        try {
            QueueRepository().savePlayQueueToServer("L", 45_000)
            dbDone()
            MediaManager.enqueue(service, listOf(child("N")), false)
            dbDone()
        } finally {
            hold.countDown()
        }
        io { held.forEach { it.join() } }
        waitSeconds(5)
        assertEquals("A L M N", saved())
        assertTrue("an entry still waiting holds the edit", waiting().let { it == null || it == "A L M N" })
        awaitServer("A L M N")
    }

    @Test
    fun aPlaybackSaveForAnItemThatIsNotInTheSavedQueueSendsNothing() {
        playThenPause()
        QueueRepository().savePlayQueueToServer("elsewhere", 45_000)
        dbDone()
        assertEquals(null, waiting())
        waitSeconds(5)
        assertEquals("L" to "30000", fake.queue.current to fake.queue.position)
        // The same save for a song of the queue does go out.
        QueueRepository().savePlayQueueToServer("L", 45_000)
        assertQueue("A L M", "L", 45_000)
    }

    @Test
    fun aSaveQueueAskedForBeforeAnEditNeverReplacesIt() {
        playThenPause()
        val block = CountDownLatch(1)
        executor().execute { block.await(30, TimeUnit.SECONDS) }
        QueueRepository().saveStoredQueue("L", 45_000)
        MediaManager.enqueue(service, listOf(child("N")), false)
        block.countDown()
        assertQueue("A L M N", "L", 30_000)
    }

    @Test
    fun saveQueueForASongThatIsNotInTheSavedQueueSendsItsOwnSongAndPosition() {
        playThenPause()
        // The server does not have this one yet, so the save is sent.
        syncQueue(false)
        MediaManager.enqueue(service, listOf(child("N")), false)
        settle()
        syncQueue(true)
        // The screen shows an item of another list, an episode say.
        QueueRepository().saveStoredQueue("elsewhere", 45_000)
        assertQueue("A L M N", "L", 30_000)
    }

    // ---- when an edit is for the server

    @Test
    fun beforeTheFirstSave_anEditStaysOnThePhone_andTheFirstPlaybackReplacesTheServerQueue() {
        fake.queue = FakeQueueServer.Saved(listOf("Z"), "Z", "1000")
        MediaManager.enqueue(service, listOf(child("N")), false)
        settle()
        waitSeconds(5)
        assertEquals("A L M N", saved())
        assertEquals(null, waiting())
        assertEquals("Z", fake.ids())
        phone.setMediaItems(listOf(a, l, m, song("N", 100)), 1, 30_000); phone.playWhenReady = true; idle()
        phoneReports().onIsPlayingChanged(true); pass(3)
        awaitServer("A L M N")
    }

    @Test
    fun aQueuePlayedWithoutTheServerAndThenEditedIsSentAsEdited() {
        fake.down = true
        phone.setMediaItems(listOf(a, l, m), 1, 30_000); phone.playWhenReady = true; idle()
        phoneReports().onIsPlayingChanged(true); pass(3)
        phone.playWhenReady = false; idle(); phoneReports().onIsPlayingChanged(false)
        waitSeconds(5)
        assertEquals("the save waits", "A L M", waiting())
        MediaManager.enqueue(service, listOf(child("N")), false)
        settle()
        assertEquals("A L M N", waiting())
        fake.down = false
        LibraryRuntime.deliverNow()
        awaitServer("A L M N")
    }

    @Test
    fun anOpenConflictKeepsItsQuestionAndGetsTheNewPhoneSide() {
        playThenPause()
        fake.queue = FakeQueueServer.Saved(listOf("Z"), "Z", "1000")
        MediaManager.enqueue(service, listOf(child("N")), false)
        settle()
        await("the conflict") { entry()?.state == QueueSnapshotOutbox.CONFLICT }
        MediaManager.enqueue(service, listOf(child("O")), false)
        settle()
        waitSeconds(5)
        assertEquals(QueueSnapshotOutbox.CONFLICT, entry()?.state)
        assertEquals("A L M N O", waiting())
        assertEquals("Z", fake.ids())
    }

    @Test
    fun withSyncOffAnEditIsNotQueued_andWithItOnAgainTheNextOneIs() {
        playThenPause()
        syncQueue(false)
        MediaManager.enqueue(service, listOf(child("N")), false)
        settle()
        waitSeconds(5)
        assertEquals("A L M N", saved())
        assertEquals(null, waiting())
        syncQueue(true)
        MediaManager.enqueue(service, listOf(child("O")), false)
        assertQueue("A L M N O", "L", 30_000)
    }

    @Test
    fun aWaitingChangeStaysWhenTheQueueIsEmptiedBySigningOut() {
        playThenPause()
        fake.down = true
        MediaManager.enqueue(service, listOf(child("N")), false)
        settle()
        MediaManager.reset(browser(), server)
        settle()
        waitSeconds(2)
        assertEquals("", saved())
        assertEquals("A L M N", waiting())
        fake.down = false
        LibraryRuntime.deliverNow()
        awaitServer("A L M N")
    }

    @Test
    fun anEmptiedQueueIsNotSent() {
        playThenPause()
        val before = fake.saves.size
        MediaManager.clearDatabase(server)
        settle()
        waitSeconds(5)
        assertEquals(null, waiting())
        assertEquals("A L M", fake.ids())
        assertEquals(before, fake.saves.size)
    }

    @Test
    fun undoNeverSavesAnItemTheAppDoesNotKnow() {
        playThenPause()
        MediaManager.restoreQueue(browser(), QueueSnapshot(listOf(foreign("X"), own("A"), foreign("Y"), own("M")), 3, 9_000, false))
        assertQueue("A M", "M", 9_000)
    }

    @Test
    fun undoWhoseCurrentItemTheAppDoesNotKnowStartsAtTheNextOne() {
        playThenPause()
        MediaManager.restoreQueue(browser(), QueueSnapshot(listOf(own("A"), foreign("X"), own("M")), 1, 9_000, false))
        assertQueue("A M", "M", 0)
    }

    @Test
    fun undoOfAQueueTheAppDoesNotKnowLeavesTheSavedOne() {
        playThenPause()
        val before = fake.saves.size
        MediaManager.restoreQueue(browser(), QueueSnapshot(listOf(foreign("X"), foreign("Y")), 1, 9_000, false))
        settle()
        waitSeconds(5)
        assertEquals("A L M", saved())
        assertEquals(null, waiting())
        assertEquals(before, fake.saves.size)
    }

    @Test
    fun aSavedEpochThatHasEndedTakesNoChange() {
        playThenPause()
        val block = CountDownLatch(1)
        executor().execute { block.await(30, TimeUnit.SECONDS) }
        MediaManager.enqueue(service, listOf(child("N")), false)
        io {
            LibraryGraph.serverChangeCounter.beginPurge(server)
            LibraryGraph.serverChangeCounter.endPurge(server)
        }
        block.countDown()
        settle()
        assertEquals("A L M", saved())
        assertEquals(null, waiting())
    }

    // ---- the remote control

    @Test
    fun theRemoteControlsEditsAreSaved() {
        playThenPause()
        remote("append", JSONObject().put("ids", JSONArray(listOf("N"))))
        assertQueue("A L M N", "L", 30_000)
        remote("move", JSONObject().put("from", 3).put("to", 0))
        assertQueue("N A L M", "L", 30_000)
        remote("remove", JSONObject().put("from", 2).put("to", 3))
        assertQueue("N A M", "M", 0)
        remote("reorder", JSONObject().put("ids", JSONArray(listOf("M", "N", "A"))))
        assertQueue("M N A", "M", 0)
    }

    @Test
    fun theRemoteControlNeverSavesAnItemTheAppDoesNotKnow() {
        playThenPause()
        phone.addMediaItem(foreign("X")); idle()
        remote("append", JSONObject().put("ids", JSONArray(listOf("N"))))
        assertQueue("A L M N", "L", 30_000)
    }

    @Test
    fun theRemoteControlOnAQueueTheAppDoesNotKnowLeavesTheSavedOne() {
        playThenPause()
        phone.setMediaItems(listOf(foreign("X"), foreign("Y"))); idle()
        val before = fake.saves.size
        remote("move", JSONObject().put("from", 0).put("to", 1))
        settle()
        waitSeconds(5)
        assertEquals("A L M", saved())
        assertEquals(null, waiting())
        assertEquals(before, fake.saves.size)
    }

    @Test
    fun clearingFromTheRemoteControlDropsTheWaitingChange() {
        playThenPause()
        fake.down = true
        MediaManager.enqueue(service, listOf(child("N")), false)
        settle()
        assertEquals("A L M N", waiting())
        remote("clear")
        settle()
        assertEquals("", saved())
        assertEquals(null, waiting())
    }

    // ---- the remote control after the server entry was edited: the same entry and address, another account

    @Test
    fun theRemoteControlLoadsNoQueueOnceTheEntryHasAnotherUser() = refusedForAnotherUser("loadQueue", newQueueRequest())

    @Test
    fun theRemoteControlEditsNoQueueOnceTheEntryHasAnotherUser() =
        refusedForAnotherUser("editQueue", JSONObject().put("action", "append").put("ids", JSONArray(listOf("N"))))

    @Test
    fun theRemoteControlGoesOnAfterAPasswordChange() {
        playThenPause()
        val receiver = receiver()
        Preferences.setPassword("changed")
        send(receiver, "loadQueue", newQueueRequest())
        assertQueue("N O", "O", 4_000)
    }

    @Test
    fun aQueueLoadedByTheRemoteControlIsNotSavedForAnAccountThatCameMeanwhile() {
        playThenPause()
        val receiver = receiver()
        val sent = fake.saves.size
        // The entry is edited as the queue reaches the player, between the check of the request and the write.
        screen!!.addListener(object : Player.Listener {
            override fun onTimelineChanged(timeline: androidx.media3.common.Timeline, reason: Int) {
                Preferences.setUser("another-user")
            }
        })
        send(receiver, "loadQueue", newQueueRequest())
        settle()
        waitSeconds(5)
        assertEquals("rows A L M waiting null saves 0", "rows ${saved()} waiting ${waiting()} saves ${fake.saves.size - sent}")
    }

    private fun refusedForAnotherUser(what: String, request: JSONObject) {
        playThenPause()
        val receiver = receiver()
        val sent = fake.saves.size
        Preferences.setUser("another-user")
        val refused = runCatching { send(receiver, what, request) }.isFailure
        settle()
        waitSeconds(5)
        assertEquals("refused true rows A L M player A L M waiting null saves 0",
            "refused $refused rows ${saved()} player ${played()} waiting ${waiting()} saves ${fake.saves.size - sent}")
    }

    // ---- a song that is in the queue more than once

    @Test
    fun aSongAlreadyInTheQueueCanBeAddedAgain() {
        playThenPause()
        MediaManager.enqueue(browser(), child("A"), false)
        assertQueue("A L M A", "L", 30_000)
        assertEquals("A L M A", played())
    }

    @Test
    fun anAlbumHoldingAQueuedSongIsAddedWhole() {
        playThenPause()
        MediaManager.enqueue(service, listOf(child("N"), child("A")), false)
        assertQueue("A L M N A", "L", 30_000)
        assertEquals("A L M N A", played())
    }

    @Test
    fun aPlaylistWithRepeatedSongsIsAddedWhole() {
        playThenPause()
        MediaManager.enqueue(service, listOf(child("A"), child("N"), child("A")), true)
        assertQueue("A L A N A M", "L", 30_000)
        assertEquals("A L A N A M", played())
    }

    @Test
    fun removingOneOccurrenceLeavesTheOthers() {
        playThenPause()
        MediaManager.enqueue(service, listOf(child("A")), false)
        settle()
        MediaManager.remove(browser(), rows(), 3)
        assertQueue("A L M", "L", 30_000)
        assertEquals("A L M", played())
    }

    @Test
    fun movingARepeatedSongKeepsTheOccurrenceThatIsCurrent() {
        playThenPause()
        MediaManager.enqueue(service, listOf(child("L")), false)
        settle()
        // The second L moves to the front, past the first one, which is the current song.
        MediaManager.swap(browser(), rows().also { it.add(0, it.removeAt(3)) }, 3, 0)
        assertQueue("L A L M", "L", 30_000)
        assertEquals("the row of the current song", listOf(0L, 0L, 30_000L, 0L), positions())
    }

    @Test
    fun theSecondOccurrenceIsTheOneComeBackToAfterARestart() {
        playThrough()
        assertEquals("A L A", saved())
        assertEquals("the current row", 2, currentRow())
        restart()
        await("the restored queue") { phone.mediaItemCount == 3 }
        assertEquals(2, phone.currentMediaItemIndex)
    }

    @Test
    fun aSongToPlayNextFollowsTheOccurrenceThatPlays() {
        playThrough()
        MediaManager.enqueue(service, listOf(child("N")), true)
        settle()
        assertEquals("A L A N", saved())
        assertEquals("A L A N", played())
        assertEquals(2, currentRow())
    }

    @Test
    fun editsKeepTheSecondOccurrenceCurrent() {
        playThrough()
        MediaManager.enqueue(service, listOf(child("N")), false)
        settle()
        MediaManager.swap(browser(), rows().also { it.add(1, it.removeAt(3)) }, 3, 1)
        settle()
        assertEquals("A N L A", saved())
        assertEquals(3, currentRow())
        restart()
        await("the restored queue") { phone.mediaItemCount == 4 }
        assertEquals(3, phone.currentMediaItemIndex)
    }

    @Test
    fun playingARepeatedSongRecordsWhatEachPlayRecords() {
        playThrough()
        assertEquals(EXPECTED_EFFECTS, effects)
        assertEquals(EXPECTED_SAVES, saves)
        effects.clear(); saves.clear()
        MediaManager.enqueue(service, listOf(child("A")), false)
        settle()
        waitSeconds(5)
        assertEquals("an edit records nothing", "[] []", "$effects $saves")
    }

    @Test
    fun theRemoteControlActsOnTheOccurrenceItNames() {
        playThrough()
        remote("remove", JSONObject().put("from", 0).put("to", 1))
        settle()
        assertEquals("L A", saved())
        assertEquals("the second A stays the current one", 1, currentRow())
        remote("move", JSONObject().put("from", 1).put("to", 0))
        settle()
        assertEquals("A L", saved())
        assertEquals(0, currentRow())
        remote("append", JSONObject().put("ids", JSONArray(listOf("A"))))
        remote("reorder", JSONObject().put("ids", JSONArray(listOf("L", "A", "A"))))
        settle()
        assertEquals("L A A", saved())
        assertEquals("the current A, now before the added one", 1, currentRow())
    }

    @Test
    fun theScreensRestoreStartsAtTheSecondOccurrence() {
        playThrough()
        val shown = rows()
        phone.clearMediaItems(); idle(); settle()
        MediaManager.init(browser(), shown)
        await("the restored queue") { phone.mediaItemCount == 3 }
        assertEquals(2, phone.currentMediaItemIndex)
    }

    // ---- the screen puts the saved queue back into an empty player

    @Test
    fun theScreensRestoreChangesNothing() = restoreChangesNothing(sync = true)

    @Test
    fun theScreensRestoreChangesNothingWithSyncOff() = restoreChangesNothing(sync = false)

    /** The saved queue and what follows from it. Play reports are only noted by this harness, not sent. */
    @Test
    fun aFileOpenedByAnotherAppDoesNotBecomeTheSavedQueue() {
        playThenPause()
        val kept = fake.queue
        val sent = fake.saves.size
        val asked = fake.requests.size
        // As the screen builds it for an address it got no song id with: the address is the id.
        val file = openedFile("content://example.invalid/file.mp3")
        val browser = browser()
        MediaManager.playDownloadedMediaItem(browser, file)
        idle()
        waitSeconds(5)
        Mockito.verify(browser.get()).play()
        assertEquals(file.mediaId, played())

        screen!!.play(); idle()
        phoneReports().onIsPlayingChanged(true); pass(3)
        screen!!.pause(); idle()
        phoneReports().onIsPlayingChanged(false)
        phone.seekTo(45_000); idle()
        waitSeconds(5)

        assertEquals(
            "rows [] waiting [] server got [] holds $kept asked with it []",
            "rows [${saved()}] waiting ${outbox().filter { "file.mp3" in it.toString() || it.kind == QueueSnapshotOutbox.KIND }} " +
                "server got ${fake.saves.drop(sent)} holds ${fake.queue} " +
                "asked with it ${fake.requests.drop(asked).filter { "file.mp3" in it }}",
        )
    }

    @Test
    fun aPodcastEpisodeStartedOnAScreenBecomesTheSavedQueue() {
        playThenPause()
        MediaManager.startPodcast(browser(), PodcastEpisode(id = "E", title = "E", type = "podcast", streamId = "E"))
        idle()
        waitSeconds(5)
        assertEquals("E", saved())
    }

    private fun restoreChangesNothing(sync: Boolean) {
        stoppedAtTheSecondL()
        syncQueue(sync)
        // Another device saved its queue since: a restore is nothing to send over it.
        val own = fake.queue
        val others = FakeQueueServer.Saved(listOf("N", "O"), "N", "1000")
        fake.queue = others
        val rows = rowValues()
        val sent = fake.saves.size
        val screen = controller()
        assertEquals("the player is empty", 0, screen.mediaItemCount)

        MediaManager.check(browserOf(screen))
        await("the restored queue") { phone.mediaItemCount == 4 }
        waitSeconds(5)

        assertEquals(
            "rows $rows current 3 waiting null server got [] holds $others player 3 at 27000",
            "rows ${rowValues()} current ${currentRow()} waiting ${waiting()} server got ${fake.saves.drop(sent)} " +
                "holds ${fake.queue} player ${phone.currentMediaItemIndex} at ${phone.currentPosition}",
        )
        fake.queue = own

        // Then the person plays on: one save, with that song and the position of the player.
        screen.play(); idle()
        phone.seekTo(3, 45_000); idle()
        phoneReports().onIsPlayingChanged(true)
        waitSeconds(5)
        assertEquals("the current row", 3, currentRow())
        assertEquals("saves the server got", if (sync) sent + 1 else sent, fake.saves.size)
        if (sync) assertEquals(FakeQueueServer.Saved(listOf("A", "L", "M", "L"), "L", "45000"), fake.queue)
    }

    /**
     * [A, L, M, L] saved and at the server, stopped at the second L after 27 s; A and the first L were heard
     * before and keep their positions. The player is empty.
     */
    private fun stoppedAtTheSecondL() {
        phone.clearMediaItems(); idle(); settle()
        val rows = listOf("A", "L", "M", "L").mapIndexed { i, id ->
            Queue(child(id)).also {
                it.trackOrder = i
                it.serverId = server
                val heard = mapOf(0 to 5_000L, 1 to 12_000L, 3 to 27_000L)[i]
                if (heard != null) { it.lastPlay = System.currentTimeMillis() - 3 + i; it.playingChanged = heard }
            }
        }
        io {
            LibraryGraph.database.queueDao().replaceQueue(server, rows)
            LibraryGraph.queueSnapshotOutbox.enqueue(server, LibraryGraph.serverChangeCounter.current(server),
                com.gesaracino.cithara.library.queue.QueueSnapshot(rows.map { it.id }, "L", 27_000))
        }
        awaitServer("A L M L")
    }

    /** Song, position and whether it was ever played last, of each row; the time of the current one moves with playback. */
    private fun rowValues() = stored().map { "${it.id} ${it.playingChanged} ${it.lastPlay > 0}" }

    // ---- several things at once

    @Test
    fun aPurgeAnOutboxCommitAndEditsAtOnceAllEnd() {
        playThenPause()
        repeat(10) { round ->
            val commit = CompletableDeferred<Unit>()
            kotlinx.coroutines.CoroutineScope(Dispatchers.IO).launch {
                LibraryGraph.queueSnapshotOutbox.enqueue(server, LibraryGraph.serverChangeCounter.current(server),
                    com.gesaracino.cithara.library.queue.QueueSnapshot(listOf("A"), "A", round.toLong()))
                commit.complete(Unit)
            }
            val purge = kotlinx.coroutines.CoroutineScope(Dispatchers.IO).launch {
                LibraryGraph.serverChangeCounter.beginPurge(server)
                LibraryGraph.serverChangeCounter.endPurge(server)
            }
            repeat(3) { MediaManager.enqueue(service, listOf(child("N$round-$it")), false) }
            io { kotlinx.coroutines.withTimeout(20_000) { commit.await(); purge.join() } }
            dbDone()
        }
        // After all of it, a change still goes through.
        MediaManager.startQueue(browser(), listOf(child("P")), 0, 0)
        settle()
        assertEquals("P", saved())
        assertEquals("P", waiting() ?: fake.ids())
    }

    // ---- the harness

    /** What the end of a test does, with the answer to a send held back: it changes nothing in the emptied database. */
    @Test
    fun aSendStillUnderWayWritesNothingOnceTheDatabaseIsEmptied() {
        playThenPause()
        val answer = CountDownLatch(1)
        fake.holds["savePlayQueue"] = answer
        MediaManager.enqueue(service, listOf(child("N")), false)
        await("the save is on its way") { fake.asked.count { it == "savePlayQueue" } == 2 }

        emptyDatabase()
        io { LibraryGraph.database.serverDao().insertNew(Server(server, server, "user", "secret", fake.address, 0, false, null)) }
        answer.countDown()
        // Runs once the send under way has ended.
        io { kotlinx.coroutines.withTimeout(20_000) { LibraryGraph.outboxProcessor.run(server) } }

        assertEquals("the server got it", "A L M N", fake.ids())
        assertEquals("written for the next test", emptyList<String>(), outbox().map { it.kind })
    }

    private fun child(id: String) = Child(id).apply {
        title = id; artist = "Artist $id"; album = "Album $id"; duration = 200; type = "music"
    }

    // As a player hands it back: no type, nothing of the app's own.
    private fun foreign(id: String) = android.net.Uri.parse("https://example.invalid/$id.mp3").let { uri ->
        MediaItem.Builder().setMediaId(id).setUri(uri)
            .setRequestMetadata(MediaItem.RequestMetadata.Builder().setMediaUri(uri).build()).build()
    }

    private fun own(id: String) = com.gesaracino.cithara.util.MappingUtil.mapMediaItem(child(id))

    private fun openedFile(address: String): MediaItem {
        val uri = android.net.Uri.parse(address)
        val extras = android.os.Bundle().apply {
            putString("id", address); putString("uri", address); putString("type", "music")
        }
        return MediaItem.Builder().setMediaId(address).setUri(uri)
            .setMediaMetadata(androidx.media3.common.MediaMetadata.Builder().setExtras(extras).build())
            .setRequestMetadata(MediaItem.RequestMetadata.Builder().setMediaUri(uri).setExtras(extras).build())
            .build()
    }

    private fun syncQueue(on: Boolean) = App.getInstance().preferences.edit().putBoolean("queue_syncing", on).commit()

    private fun activeServerPreferences(): SharedPreferences {
        val observer = ActiveServer::class.java.declaredMethods.first { it.name.contains("getObserver") }
            .apply { isAccessible = true }.invoke(ActiveServer)
        return observer.javaClass.declaredFields.first { SharedPreferences::class.java.isAssignableFrom(it.type) }
            .apply { isAccessible = true }.get(observer) as SharedPreferences
    }

    private fun executor(owner: Class<*> = QueueRepository::class.java, name: String = "dbExecutor") =
        owner.getDeclaredField(name).apply { isAccessible = true }.get(null) as ExecutorService

    private fun dbDone() { executor().submit {}.get(20, TimeUnit.SECONDS) }

    /** Everything an edit leads to, off the main thread and back, has run. */
    private fun settle() {
        executor(MediaManager::class.java, "backgroundExecutor").submit {}.get(20, TimeUnit.SECONDS)
        idle()
        dbDone()
        idle()
    }

    private fun waitSeconds(seconds: Int) {
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(seconds.toLong())
        pass(seconds.toLong())
        while (System.nanoTime() < end) { idle(); Thread.sleep(20) }
        settle()
    }

    private fun await(what: String, condition: () -> Boolean) {
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(20)
        while (!condition()) {
            assertTrue("never: $what", System.nanoTime() < end)
            idle(); Thread.sleep(20)
        }
    }

    /** A controller of the session, as the app's screens have one: what it gives goes through the session callback. */
    private fun controller(): MediaController {
        val session = field(BaseMediaService::class.java, "mediaLibrarySession") as MediaSession
        val connecting = MediaController.Builder(ApplicationProvider.getApplicationContext(), session.token).buildAsync()
        await("the controller") { connecting.isDone }
        return connecting.get().also { idle() }
    }

    private fun browserOf(screen: MediaController): ListenableFuture<MediaBrowser> = Futures.immediateFuture(
        Mockito.mock(MediaBrowser::class.java, AdditionalAnswers.delegatesTo<MediaBrowser>(screen)),
    )

    /** What the screens use: the controller, so that the session takes part. It does not start playback by itself. */
    private fun browser(): ListenableFuture<MediaBrowser> {
        val connected = screen ?: controller().also { screen = it }
        idle()
        val browser = browserOf(connected).get()
        Mockito.doNothing().`when`(browser).play()
        return Futures.immediateFuture(browser)
    }

    private fun rows(): MutableList<Child> = stored().toMutableList()

    private fun stored() = io { LibraryGraph.database.queueDao().getAllSimple(server) }

    private fun saved() = stored().joinToString(" ") { it.id }

    private fun positions() = stored().map { if (it.lastPlay > 0) it.playingChanged else 0 }

    private fun currentRow(): Int {
        val rows = stored()
        return rows.indices.maxByOrNull { rows[it].lastPlay }!!
    }

    private fun played() = (0 until phone.mediaItemCount).joinToString(" ") { phone.getMediaItemAt(it).mediaId }

    private fun entry() = outbox().singleOrNull { it.kind == QueueSnapshotOutbox.KIND }

    private fun desired(): JSONObject? = entry()?.let { JSONObject(it.payload).getJSONObject("desired") }

    private fun words(ids: JSONArray) = (0 until ids.length()).joinToString(" ") { ids.getString(it) }

    /** The songs of the change that waits to be sent, or null when none waits. */
    private fun waiting(): String? = desired()?.let { words(it.getJSONArray("ids")) }

    /**
     * The saved rows are [ids]; the change waits in the outbox or is at the server already; the server gets it with
     * the song to come back to and its position, without anything more being done.
     */
    private fun assertQueue(ids: String, current: String, position: Long) {
        settle()
        assertEquals("saved rows", ids, saved())
        val waiting = desired()
        val atServer = fake.ids() == ids
        assertTrue("the change waits or was sent, not ${waiting?.let { words(it.getJSONArray("ids")) }}",
            atServer || waiting?.let { words(it.getJSONArray("ids")) } == ids)
        await("the server holds $ids at $current $position; it holds ${fake.ids()} ${fake.queue.current} ${fake.queue.position}") {
            fake.ids() == ids && fake.queue.current == current && fake.queue.position == "$position"
        }
        await("nothing waits") { entry() == null }
    }

    private fun awaitServer(ids: String) {
        await("the server holds $ids") { fake.ids() == ids }
        await("nothing waits") { entry() == null }
    }

    private fun playThenPause(at: Int = 1) {
        phone.setMediaItems(listOf(a, l, m), at, 30_000); phone.playWhenReady = true; idle()
        phoneReports().onIsPlayingChanged(true); pass(3)
        phone.playWhenReady = false; idle(); phoneReports().onIsPlayingChanged(false)
        pass(5)
        awaitEverythingSent()
        assertEquals("the queue reached the server before the edit ${outbox().map { it.kind + " " + it.state + " " + it.attempts }} purge=${LibraryGraph.serverChangeCounter.current(server)} saved=${saved()}", "A L M", fake.ids())
        assertEquals(null, waiting())
    }

    /** [A, L, A] played through to the second A, which is paused at 0. */
    private fun playThrough() {
        io {
            LibraryGraph.database.queueDao().replaceQueue(server, listOf("A", "L", "A").mapIndexed { i, id ->
                com.gesaracino.cithara.model.Queue(id, i, 0, 0, null, server)
            })
        }
        phone.setMediaItems(listOf(a, l, a), 0, 0); phone.playWhenReady = true; idle()
        phoneReports().onIsPlayingChanged(true); waitSeconds(1)
        phone.seekTo(1, 0); idle(); waitSeconds(1)
        phone.seekTo(2, 0); idle(); waitSeconds(1)
        phone.playWhenReady = false; idle(); phoneReports().onIsPlayingChanged(false)
        waitSeconds(4)
    }

    private fun restart() {
        screen = null
        controllers.last().destroy()
        drain()
        startApp()
        await("the restored queue") { phone.mediaItemCount > 0 }
    }

    private fun remote(action: String, request: JSONObject = JSONObject()): JSONObject {
        val answer = send(receiver(), "editQueue", request.put("action", action))
        assertTrue("the edit is accepted", answer.optBoolean("ok"))
        return answer
    }

    /** The remote control of this phone, started for the account in use now, with the phone "peer" paired. */
    private fun receiver(): LanReceiverService {
        val receiver = Robolectric.buildService(LanReceiverService::class.java).get()
        fun set(name: String, value: Any?) = LanReceiverService::class.java.getDeclaredField(name).apply { isAccessible = true }.set(receiver, value)
        set("browserFuture", browser())
        set("serverIdentity", Preferences.getServer())
        set("account", SignedInAccount.current())
        LanReceiverService.prefs(receiver).edit().putStringSet("trusted", setOf("peer")).commit()
        return receiver
    }

    /** What the paired phone sends, to "loadQueue" or "editQueue". Throws what the receiver refuses with. */
    private fun send(receiver: LanReceiverService, what: String, request: JSONObject): JSONObject {
        request.put("server", LanWire.fingerprint(Preferences.getServer()!!.trimEnd('/').toByteArray()))
            .put("revision", LanWire.fingerprint(played().split(" ").joinToString("\u0000").toByteArray()))
        val method = LanReceiverService::class.java.getDeclaredMethod(what, JSONObject::class.java, String::class.java)
            .apply { isAccessible = true }
        val task = java.util.concurrent.FutureTask { method.invoke(receiver, request, "peer") as JSONObject }
        Thread(task).start()
        await("the remote control's request") { task.isDone }
        val answer = task.get()
        shadowOf(Looper.getMainLooper()).idle()
        return answer
    }

    private fun newQueueRequest() = JSONObject().put("ids", JSONArray(listOf("N", "O"))).put("index", 1).put("position", 4_000)

    private companion object {
        val EXPECTED_EFFECTS = listOf("now:A", "lastPlayed:L", "lastPlayed:A")
        val EXPECTED_SAVES = listOf("A" to 0L, "L" to 0L, "A" to 0L)
    }
}

/** A Subsonic server that keeps one play queue and knows any song. */
internal class FakeQueueServer {
    data class Saved(val ids: List<String>, val current: String?, val position: String?)

    @Volatile var queue = Saved(emptyList(), null, null)
    @Volatile var down = false
    @Volatile var leavesZeroOut = false
    val saves = CopyOnWriteArrayList<Saved>()

    /** Every request as it came: its path with the query, and its body. */
    val requests = CopyOnWriteArrayList<String>()

    /** Operations whose answer waits for the latch, and the operations asked for. */
    val holds = java.util.concurrent.ConcurrentHashMap<String, java.util.concurrent.CountDownLatch>()
    val asked = CopyOnWriteArrayList<String>()

    /** The radio stations of the answer (none by default); null: that request fails. */
    @Volatile var stations: String? = ""
    val web = MockWebServer()

    init {
        web.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (down) return MockResponse.Builder().code(503).build()
                val operation = request.requestUrl!!.encodedPath.substringAfterLast('/').removeSuffix(".view")
                val body = request.body.readUtf8()
                requests += "${request.path} $body"
                asked += operation
                holds[operation]?.await(60, java.util.concurrent.TimeUnit.SECONDS)
                val form = okhttp3.HttpUrl.Builder().scheme("http").host("x").encodedQuery(body).build()
                fun all(name: String) = request.requestUrl!!.queryParameterValues(name).filterNotNull() +
                    form.queryParameterValues(name).filterNotNull()
                val inner = when (operation) {
                    "savePlayQueue" -> {
                        queue = Saved(all("id"), all("current").firstOrNull(), all("position").firstOrNull())
                        saves += queue
                        ""
                    }
                    "getInternetRadioStations" -> stations ?: return MockResponse.Builder().code(500).build()
                    "getSong" -> all("id").first().let { ""","song":{"id":"$it","title":"$it","type":"music","duration":200,"isDir":false}""" }
                    "getPlayQueue" -> queue.takeIf { it.ids.isNotEmpty() }?.let { saved ->
                        val entries = saved.ids.joinToString { """{"id":"$it","title":"$it","isDir":false}""" }
                        ""","playQueue":{"current":"${saved.current}",${if (leavesZeroOut && saved.position == "0") "" else """"position":${saved.position},"""}"username":"user","changed":"2026-01-01T00:00:00Z","changedBy":"x","entry":[$entries]}"""
                    } ?: ""
                    else -> ""
                }
                return MockResponse.Builder().code(200).addHeader("Content-Type", "application/json")
                    .body("""{"subsonic-response":{"status":"ok","version":"1.16.1","type":"fake","serverVersion":"1"$inner}}""").build()
            }
        }
        web.start()
    }

    val address get() = "http://localhost:${web.port}"

    fun ids() = queue.ids.joinToString(" ")
}
