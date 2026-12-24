package com.gesaracino.cithara.service

import android.content.SharedPreferences
import androidx.lifecycle.MutableLiveData
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaBrowser
import androidx.media3.session.MediaController
import androidx.media3.session.MediaSession
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.util.concurrent.Futures
import com.gesaracino.cithara.App
import com.gesaracino.cithara.library.LibraryGraph
import com.gesaracino.cithara.library.queue.QueueSnapshotOutbox
import com.gesaracino.cithara.library.server.ActiveServer
import com.gesaracino.cithara.model.Queue
import com.gesaracino.cithara.model.Server
import com.gesaracino.cithara.repository.QueueRepository
import com.gesaracino.cithara.repository.SongRepository
import com.gesaracino.cithara.subsonic.models.Child
import com.gesaracino.cithara.ui.queue.QueueRemoval
import com.gesaracino.cithara.util.Preferences
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.AdditionalAnswers
import org.mockito.Mockito
import org.mockito.kotlin.anyOrNull
import org.robolectric.annotation.Config
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.TimeUnit
import com.gesaracino.cithara.library.queue.QueueSnapshot as SentQueue

/**
 * "Undo" pressed when another account is in use than the one whose queue it holds: that account's saved queue, what
 * waits for its server and its server stay as they are. A replaced queue is put back to play, without its data, so
 * nothing of it is recorded; a removal stays. Both accounts know the same song ids.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [33])
@UnstableApi
class CastUndoAfterAccountChangeTest : CastAccountHarness() {
    private class Who(val id: String, val user: String, val server: FakeQueueServer)

    // Left running after the test: a send still under way would otherwise find it gone and leave the process offline.
    private val first = FakeQueueServer()
    private val second = FakeQueueServer()
    private val mine = Who("srv", "user", first)
    private val anotherServer = Who("other", "user", second)
    private val anotherUser = Who("other", "another-user", first)
    private val userEditedInPlace = Who("srv", "another-user", first)

    @Before
    fun realServers() {
        inUse(mine)
        io { LibraryGraph.database.queueDao().replaceQueue(mine.id, rowsOf(mine.id, "A", "L", "M")) }
    }

    // The object that reads the active server outlives a test, with the preferences of the first one.
    @After
    fun forgetStoredServer() {
        storedPreferences().edit().remove("server_id").commit()
    }

    // ---- "Queue replaced", undone on the phone

    @Test
    fun undoOfTheQueueReplaced_onAnotherServer_onlyPlaysIt() = queueReplacedUndoneAfterAChangeTo(anotherServer)

    @Test
    fun undoOfTheQueueReplaced_asAnotherUserOfTheServer_onlyPlaysIt() = queueReplacedUndoneAfterAChangeTo(anotherUser)

    @Test
    fun undoOfTheQueueReplaced_afterTheUserNameOfTheEntryIsEdited_onlyPlaysIt() =
        queueReplacedUndoneAfterAChangeTo(userEditedInPlace)

    @Test
    fun undoOfTheQueueReplaced_withTheChangeWhileItsSongsAreRead_onlyPlaysIt() {
        val screen = playingItsQueue()
        val kept = replaced(screen)
        val hold = CountDownLatch(1)
        (MediaManager::class.java.getDeclaredField("backgroundExecutor").apply { isAccessible = true }.get(null) as ExecutorService)
            .execute { hold.await(20, TimeUnit.SECONDS) }
        MediaManager.restoreQueue(future(screen), kept)
        switchTo(anotherServer)

        assertOnlyPlayed(anotherServer, screen) {
            hold.countDown()
            settleWrites()
        }
    }

    @Test
    fun undoOfTheQueueReplaced_byTheSameAccount_putsItBack() {
        val screen = playingItsQueue()
        val kept = replaced(screen)
        atItsServer(mine, "N")

        restore(screen, kept)

        assertPutBack(screen)
    }

    @Test
    fun undoThroughTheSession_neverSavesAnItemWithoutTheAppsData() {
        val screen = playingItsQueue()
        atItsServer(mine, "N")
        val uri = android.net.Uri.parse("https://example.invalid/X.mp3")
        val anothers = MediaItem.Builder().setMediaId("X").setUri(uri)
            .setRequestMetadata(MediaItem.RequestMetadata.Builder().setMediaUri(uri).build()).build()

        restore(screen, QueueSnapshot(listOf(anothers, appSong(l), appSong(m)), 1, 9_000, false))

        await("what may be saved reaches the server") { first.ids() == "L M" && waiting(mine.id) == null }
        waitSeconds(5)
        assertEquals("L M", words(rowsStored(mine.id).map { it.id }))
        assertEquals("L" to "9000", first.queue.current to first.queue.position)
        assertEquals("it is still played", "X L M", ids(screen))
    }

    @Test
    fun undoThroughTheSession_withTheCurrentItemLastAndNotSaved_comesBackToTheSongBeforeIt() {
        val screen = playingItsQueue()
        atItsServer(mine, "N")
        val uri = android.net.Uri.parse("https://example.invalid/X.mp3")
        val anothers = MediaItem.Builder().setMediaId("X").setUri(uri)
            .setRequestMetadata(MediaItem.RequestMetadata.Builder().setMediaUri(uri).build()).build()

        restore(screen, QueueSnapshot(listOf(appSong(l), appSong(m), anothers), 2, 9_000, false))

        await("what may be saved reaches the server") { first.ids() == "L M" && waiting(mine.id) == null }
        waitSeconds(5)
        assertEquals("L M", words(rowsStored(mine.id).map { it.id }))
        assertEquals("M" to "0", first.queue.current to first.queue.position)
        assertEquals("it is still played", "L M X", ids(screen))
    }

    // ---- a removal on the queue screen, undone

    @Test
    fun undoOfARemoval_onAnotherServer_changesNothing() = removalUndoneAfterAChangeTo(anotherServer)

    @Test
    fun undoOfARemoval_asAnotherUserOfTheServer_changesNothing() = removalUndoneAfterAChangeTo(anotherUser)

    @Test
    fun undoOfARemoval_byTheSameAccount_putsItBack() {
        val screen = playingItsQueue()
        atItsServer(mine, "A", "L", "M")
        val rows = rowsStored(mine.id)
        val removal = QueueRemoval(listOf(rows[2]), 2)
        MediaManager.remove(future(screen), rows.toMutableList<Child>(), 2)
        await("the removal at the server") { first.ids() == "A L" }

        undo(screen, rowsStored(mine.id), removal)

        settleWrites()
        assertPutBack(screen)
    }

    // ---- the account changes while Cast stays connected, before the Cast player's next report

    @Test
    fun undoOnCast_ofAQueueShownFromAnotherServer_onlyPlaysIt() = castQueueUndoneAfterAChangeTo(anotherServer)

    @Test
    fun undoOnCast_ofAQueueShownFromAnotherUser_onlyPlaysIt() = castQueueUndoneAfterAChangeTo(anotherUser)

    @Test
    fun undoOnCast_ofTheAccountsOwnQueue_putsItBack() {
        val one = castOfItsQueue()
        val screen = controller()
        val kept = replaced(screen)
        one.showsTheQueueJustSent()
        assertEquals("N", ids(screen))
        atItsServer(mine, "N")
        sent.clear()

        restore(screen, kept)

        assertEquals("A L M", words(rowsStored(mine.id).map { it.id }))
        await("the server holds the queue") { first.ids() == "A L M" }
        val given = loadedItems()
        assertEquals("the receiver is given the queue", "A L M",
            words((0 until given.length()).map { given.getJSONObject(it).getJSONObject("media").getString("contentId").substringAfter('/') }))
    }

    // ---- songs asked for before a change of account and answered after it

    @Test
    fun songsOfContinuousPlayAnsweredAfterAChangeAreNotAdded() = answeredAfterAChange(
        ask = { repository, answer ->
            Mockito.`when`(repository.getContinuousMix(anyOrNull(), anyOrNull(), Mockito.anyInt())).thenReturn(answer)
        },
        request = { MediaManager.continuousPlay(session().currentMediaItem!!, service) },
    )

    @Test
    fun randomSongsOfContinuousPlayAnsweredAfterAChangeAreNotAdded() {
        App.getInstance().preferences.edit().putBoolean("fallback_to_random_tracks", true).commit()
        answeredAfterAChange(
            ask = { repository, answer ->
                Mockito.`when`(repository.getContinuousMix(anyOrNull(), anyOrNull(), Mockito.anyInt()))
                    .thenReturn(MutableLiveData(emptyList()))
                Mockito.`when`(repository.getRandomSample(Mockito.anyInt(), anyOrNull(), anyOrNull(), anyOrNull())).thenReturn(answer)
            },
            request = { MediaManager.continuousPlay(session().currentMediaItem!!, service) },
        )
    }

    @Test
    fun songsOfAnInstantMixAnsweredAfterAChangeAreNotAdded() = answeredAfterAChange(
        ask = { repository, answer ->
            Mockito.`when`(repository.getInstantMixReporting(anyOrNull(), anyOrNull(), Mockito.anyInt(), anyOrNull())).thenReturn(answer)
        },
        request = { MediaManager.instantMixReplacingUpcoming(session().currentMediaItem!!, service, {}, null) },
    )

    private fun answeredAfterAChange(ask: (SongRepository, MutableLiveData<List<Child>>) -> Unit, request: () -> Unit) {
        runContinuousPlay = true
        val answer = MutableLiveData<List<Child>>()
        Mockito.mockConstruction(SongRepository::class.java) { repository, _ -> ask(repository, answer) }.use {
            val screen = playingItsQueue()
            request()
            idle()
            switchTo(anotherServer)

            assertUntouchedBy(anotherServer, screen) {
                answer.value = listOf(Child("X").apply { title = "X"; type = "music" })
                settleWrites()
            }
        }
    }

    // ---- the stories

    private fun queueReplacedUndoneAfterAChangeTo(to: Who) {
        val screen = playingItsQueue()
        val kept = replaced(screen)
        switchTo(to)

        assertOnlyPlayed(to, screen) { restore(screen, kept) }
    }

    private fun removalUndoneAfterAChangeTo(to: Who) {
        val screen = playingItsQueue()
        val rows = rowsStored(mine.id)
        val removal = QueueRemoval(listOf(rows[2]), 2)
        MediaManager.remove(future(screen), rows.toMutableList<Child>(), 2)
        settleWrites()
        switchTo(to)

        // As the screen does it: the rows it shows now, and the place the song left from, inside them.
        assertUntouchedBy(to, screen) { undo(screen, rowsStored(to.id), removal.copy(index = 1)) }
    }

    private fun castQueueUndoneAfterAChangeTo(to: Who) {
        val one = castOfItsQueue()
        val screen = controller()
        becomeTheAccount(to)
        assertEquals("the queue is still shown", "A L M", ids(screen))
        assertEquals("with its data", "music", screen.getMediaItemAt(1).mediaMetadata.extras?.getString("type"))
        val kept = replaced(screen)
        // Then the receiver shows the new queue, while the bar with "Undo" is still there.
        one.showsTheQueueJustSent()
        assertEquals("N", ids(screen))
        await("what was started is at the server") { waiting(to.id) == null }

        assertOnlyPlayed(to, screen) {
            restore(screen, kept)
            // The receiver takes the songs and shows them.
            one.shows(loadedItems(), 10, 1, 500, 11, "LOAD")
            pass(40)
        }
    }

    /** [mine]'s queue [A, L, M], cast at L and shown by the receiver. */
    private fun castOfItsQueue(): Link {
        phone.setMediaItems(listOf(a, l, m).map(::appSong), 1, 27_942); phone.playWhenReady = true; idle()
        val one = startSession()
        firstItems = loadedItems()
        one.shows(firstItems, 1, 1, 120, 1, "LOAD")
        pass(40)
        return one
    }

    /** [mine]'s queue [A, L, M] on the phone, at L, and at its server. */
    private fun playingItsQueue(): MediaController {
        session().setMediaItems(listOf(a, l, m).map(::appSong), 1, 1_000); idle()
        return controller()
    }

    /** Something else is started: what "Queue replaced" keeps for its "Undo". */
    private fun replaced(screen: MediaController): QueueSnapshot {
        val kept = QueueSnapshot.captureBeforeReplacing(screen, listOf(n))!!
        screen.setMediaItems(listOf(appSong(n)), 0, 0); idle()
        return kept
    }

    /** [to] is the account in use, with its own queue [N] saved, at its server and in the player. */
    private fun switchTo(to: Who) {
        becomeTheAccount(to)
        session().setMediaItems(listOf(appSong(n)), 0, 0); idle()
    }

    private fun becomeTheAccount(to: Who) {
        inUse(to)
        atItsServer(to, "N")
    }

    /** [ids] is the saved queue of [who], and its server has it too. */
    private fun atItsServer(who: Who, vararg ids: String) {
        io {
            LibraryGraph.database.queueDao().replaceQueue(who.id, rowsOf(who.id, *ids))
            LibraryGraph.queueSnapshotOutbox.enqueue(who.id, LibraryGraph.serverChangeCounter.current(who.id), SentQueue(ids.toList(), ids[0], 0))
        }
        await("the queue at its server") { who.server.ids() == words(ids.toList()) && waiting(who.id) == null }
    }

    private fun assertUntouchedBy(who: Who, screen: MediaController, undo: () -> Unit) {
        val savedBefore = who.server.saves.size
        val shownBefore = ids(screen)
        sent.clear()
        undo()
        val rows = words(rowsStored(who.id).map { it.id })
        val waiting = waiting(who.id)
        waitSeconds(5)
        assertEquals(
            "rows [N] waiting [null] server got [] player [$shownBefore] receiver got []",
            "rows [$rows] waiting [$waiting] server got ${who.server.saves.drop(savedBefore).map { words(it.ids) }} " +
                "player [${ids(screen)}] receiver got ${sent.map { it.getString("type") }.filter { it == "LOAD" || it == "QUEUE_INSERT" }}",
        )
    }

    /** Nothing of [who] changes; the player has the songs back without their data, so nothing of them is recorded. */
    private fun assertOnlyPlayed(who: Who, screen: MediaController, undo: () -> Unit) {
        val savedBefore = who.server.saves.size
        undo()
        val rows = words(rowsStored(who.id).map { it.id })
        val waiting = waiting(who.id)
        waitSeconds(5)
        val withData = (0 until screen.mediaItemCount).map(screen::getMediaItemAt)
            .filter { it.mediaMetadata.extras?.getString("type") != null }.map { it.mediaId }
        assertEquals(
            "rows [N] waiting [null] server got [] player [A L M] with data []",
            "rows [$rows] waiting [$waiting] server got ${who.server.saves.drop(savedBefore).map { words(it.ids) }} " +
                "player [${ids(screen)}] with data $withData",
        )
        assertEquals("plays, positions, history of the songs put back", "[] []", "${savedPlays(who.id)} ${historyRows(who.id)}")
    }

    private fun assertPutBack(screen: MediaController) {
        assertEquals("A L M", words(rowsStored(mine.id).map { it.id }))
        await("the server holds the queue") { first.ids() == "A L M" && waiting(mine.id) == null }
        assertEquals("A L M", ids(screen))
    }

    // ---- the screen's two "Undo"

    private fun restore(screen: MediaController, kept: QueueSnapshot) {
        MediaManager.restoreQueue(future(screen), kept)
        settleWrites()
    }

    private fun undo(screen: MediaController, shown: List<Queue>, removal: QueueRemoval) {
        MediaManager.undoRemoval(future(screen), shown, removal.songs, removal.index, removal.account)
        settleWrites()
    }

    // ---- the harness

    private fun inUse(who: Who) {
        activeServer.`when`<String?> { ActiveServer.current() }.thenReturn(who.id)
        // Part of the work runs off the test thread, which reads the stored preference.
        storedPreferences().edit().putString("server_id", who.id).commit()
        Preferences.setServerId(who.id)
        Preferences.setPassword("secret")
        io { LibraryGraph.database.serverDao().update(Server(who.id, who.id, who.user, "secret", who.server.address, 0, false, null)) }
        signIn(who.server.address, who.user)
    }

    private fun storedPreferences(): SharedPreferences {
        val observer = ActiveServer::class.java.declaredMethods.first { it.name.contains("getObserver") }
            .apply { isAccessible = true }.invoke(ActiveServer)
        return observer.javaClass.declaredFields.first { SharedPreferences::class.java.isAssignableFrom(it.type) }
            .apply { isAccessible = true }.get(observer) as SharedPreferences
    }

    private fun rowsOf(of: String, vararg ids: String) = ids.mapIndexed { i, id -> Queue(id, i, 0, 0, null, of) }

    private fun appSong(item: MediaItem) = item.buildUpon().setRequestMetadata(
        MediaItem.RequestMetadata.Builder().setMediaUri(item.localConfiguration!!.uri)
            .setExtras(android.os.Bundle().apply { putString("id", item.mediaId) }).build(),
    ).build()

    private fun controller(): MediaController {
        val session = field(BaseMediaService::class.java, "mediaLibrarySession") as MediaSession
        val future = MediaController.Builder(ApplicationProvider.getApplicationContext(), session.token).buildAsync()
        repeat(300) { if (!future.isDone) { idle(); Thread.sleep(10) } }
        return future.get(1, TimeUnit.SECONDS).also { idle() }
    }

    private fun future(screen: MediaController) = Futures.immediateFuture(
        Mockito.mock(MediaBrowser::class.java, AdditionalAnswers.delegatesTo<MediaBrowser>(screen)),
    )

    private fun ids(player: Player) = words((0 until player.mediaItemCount).map { player.getMediaItemAt(it).mediaId })

    private fun words(ids: List<String>) = ids.joinToString(" ")

    private fun rowsStored(of: String) = io { LibraryGraph.database.queueDao().getAllSimple(of) }

    private fun waiting(of: String): String? = outbox(of).singleOrNull { it.kind == QueueSnapshotOutbox.KIND }?.let {
        val ids = JSONObject(it.payload).getJSONObject("desired").getJSONArray("ids")
        words((0 until ids.length()).map(ids::getString))
    }

    /** Everything an "Undo" leads to, off the main thread and back, has run. */
    private fun settleWrites() {
        repeat(2) {
            for ((owner, name) in listOf(MediaManager::class.java to "backgroundExecutor", QueueRepository::class.java to "dbExecutor")) {
                (owner.getDeclaredField(name).apply { isAccessible = true }.get(null) as ExecutorService).submit {}.get(20, TimeUnit.SECONDS)
                idle()
            }
        }
    }

    private fun waitSeconds(seconds: Int) {
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(seconds.toLong())
        pass(seconds.toLong())
        while (System.nanoTime() < end) { idle(); Thread.sleep(20) }
        settleWrites()
    }

    private fun await(what: String, condition: () -> Boolean) {
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(20)
        while (!condition()) {
            assertTrue("never: $what", System.nanoTime() < end)
            idle(); Thread.sleep(20)
        }
    }
}
