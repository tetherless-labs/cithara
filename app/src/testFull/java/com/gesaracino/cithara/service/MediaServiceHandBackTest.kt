package com.gesaracino.cithara.service

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Bundle
import android.os.Looper
import androidx.media3.cast.CastPlayer
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.DeviceInfo
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.common.text.CueGroup
import androidx.media3.common.util.Size
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.App
import com.gesaracino.cithara.cast.CastMediaItemConverter
import com.gesaracino.cithara.library.LibraryGraph
import com.gesaracino.cithara.library.bookmark.BookmarkDeletionOutbox
import com.gesaracino.cithara.library.bookmark.BookmarkPositionOutbox
import com.gesaracino.cithara.model.Server
import com.gesaracino.cithara.repository.ResumeBookmarkSync
import com.gesaracino.cithara.library.server.ActiveServer
import com.gesaracino.cithara.model.Queue
import com.gesaracino.cithara.repository.QueueRepository
import com.gesaracino.cithara.testutil.library.LibraryWork
import com.gesaracino.cithara.upnp.UpnpControlPoint
import com.gesaracino.cithara.upnp.UpnpDevice
import com.gesaracino.cithara.upnp.UpnpPlayer
import com.gesaracino.cithara.upnp.UpnpRouteProvider
import com.gesaracino.cithara.util.Preferences
import com.google.android.gms.cast.framework.CastContext
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability
import com.google.android.gms.tasks.TaskCompletionSource
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito
import org.mockito.MockedConstruction
import org.mockito.MockedStatic
import org.mockito.invocation.InvocationOnMock
import org.mockito.kotlin.any
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.robolectric.Robolectric
import org.robolectric.android.controller.ServiceController
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowLooper
import org.robolectric.shadows.ShadowNetworkCapabilities
import java.util.concurrent.TimeUnit

/**
 * At a Cast or UPnP hand-over the service saves a resume position only for the player the session currently uses, never
 * for the item a player still showed from before it, and never past the start of an item that just finished.
 *
 * SIMULATED verification: the real Full [MediaService] and real ExoPlayers under Robolectric; the Cast player is a
 * Mockito stand-in (as in [MediaServiceCastInitTest]) whose queue, index and position the test sets and whose service
 * listener the test drives. No Cast device, no real CastPlayer event sequence. Media3's REMOVE discontinuity at the
 * hand-back is observed behaviour; the correction does not depend on it, only on which player reports.
 *
 * Persistence is the real path up to the network: `MediaManager.setResumePoint` and `deleteResumePoint` run for real
 * (the queue table, the resume store in the real `Preferences`, the real `ResumeBookmarkSync` ordering queue and the
 * bookmark outbox rows in the real Room database). Only the outbox's network send is not exercised (no server); a
 * restart is simulated by destroying the service, creating a new one and reading the storage again (the process, its
 * object singletons and the in-memory Room instance are not torn down).
 */
@RunWith(AndroidJUnit4::class)
@UnstableApi
class MediaServiceHandBackTest {
    private lateinit var availability: MockedStatic<GoogleApiAvailability>
    private lateinit var castContextStatic: MockedStatic<CastContext>
    private lateinit var castPlayers: MockedConstruction<CastPlayer>
    private lateinit var manager: MockedStatic<MediaManager>
    private lateinit var activeServer: MockedStatic<ActiveServer>
    private val tasks = mutableListOf<TaskCompletionSource<CastContext>>()
    private val castListeners = mutableListOf<Player.Listener>()
    private val controllers = mutableListOf<ServiceController<MediaService>>()
    private val extraPlayers = mutableListOf<ExoPlayer>()

    private var castQueue: List<MediaItem> = emptyList()
    private var castIndex = 0
    private var castPos = 0L
    private var castPlaying = false
    private var castFirstId = 1 // the window uid of the Cast queue's first item; the next items count up from it
    private var castLoaded: List<MediaItem> = emptyList() // the last queue the service loaded into the Cast player

    private sealed class Call {
        class Save(val id: String?, val ms: Long) : Call()
        class Complete(val id: String?) : Call()
    }
    private val calls = mutableListOf<Call>()
    // What playback reports besides positions, as "play:L": plays, now playing, history, last played, continue play.
    private val effects = mutableListOf<String>()
    private val server = "srv"

    private fun music(id: String, seconds: Int) = MediaItem.Builder().setMediaId(id).setUri("file:///nonexistent/$id.mp3")
        .setMediaMetadata(MediaMetadata.Builder().setTitle(id).setExtras(Bundle().apply {
            putString("type", "music"); putInt("duration", seconds)
        }).build()).build()

    private fun radio(id: String) = MediaItem.Builder().setMediaId(id).setUri("file:///nonexistent/$id.mp3")
        .setMediaMetadata(MediaMetadata.Builder().setTitle(id).setExtras(Bundle().apply { putString("type", "radio") }).build()).build()

    private val itemA = music("A", 200)
    private val itemL = music("L", 800) // over 10 minutes: resumable, so it reaches the resume store
    private val itemR = radio("R")
    private val itemM = music("M", 800)

    private class StandInTimeline(private val items: List<MediaItem>, private val firstId: Int) : Timeline() {
        override fun getWindowCount() = items.size
        override fun getWindow(windowIndex: Int, window: Window, defaultPositionProjectionUs: Long) = window.also {
            it.uid = firstId + windowIndex; it.mediaItem = items[windowIndex]
            it.firstPeriodIndex = windowIndex; it.lastPeriodIndex = windowIndex
        }
        override fun getPeriodCount() = items.size
        override fun getPeriod(periodIndex: Int, period: Period, setIds: Boolean) =
            period.also { it.windowIndex = periodIndex; it.uid = firstId + periodIndex }
        override fun getIndexOfPeriod(uid: Any) = items.indices.firstOrNull { firstId + it == uid } ?: -1
        override fun getUidOfPeriod(periodIndex: Int): Any = firstId + periodIndex
    }

    @Before
    fun setUp() {
        // The process-wide Room database and preferences are shared by the suite: start from empty ones.
        App.getInstance().preferences.edit().clear().commit()
        val context = ApplicationProvider.getApplicationContext<Context>()
        // Saving a position wakes the outbox, which builds the process-wide connectivity monitor: it must see the
        // usual online network, as it would in the app, because a monitor built here outlives this test class.
        val connectivity = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val capabilities = ShadowNetworkCapabilities.newInstance()
        shadowOf(capabilities).addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        shadowOf(capabilities).addCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        shadowOf(capabilities).addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
        shadowOf(connectivity).setNetworkCapabilities(connectivity.activeNetwork, capabilities)
        // The active server is answered on the test thread only: the outbox's own worker threads see no server, so
        // nothing is sent over the network and no reachability state is left behind for other tests.
        activeServer = Mockito.mockStatic(ActiveServer::class.java)
        activeServer.`when`<String?> { ActiveServer.current() }.thenReturn(server)
        io {
            LibraryGraph.database.clearAllTables()
            LibraryGraph.database.serverDao().insertNew(Server(server, server, "user", "secret", "https://example.invalid", 0, false, null))
            LibraryGraph.database.queueDao().insertAll(listOf(Queue("A", 0, 0, 0, null, server), Queue("L", 1, 0, 0, null, server)))
        }

        val api = mock<GoogleApiAvailability> { on { isGooglePlayServicesAvailable(any()) } doReturn ConnectionResult.SUCCESS }
        availability = Mockito.mockStatic(GoogleApiAvailability::class.java)
        availability.`when`<GoogleApiAvailability> { GoogleApiAvailability.getInstance() }.thenReturn(api)
        castContextStatic = Mockito.mockStatic(CastContext::class.java)
        castContextStatic.`when`<Any> { CastContext.getSharedInstance(any(), any()) }.thenAnswer {
            TaskCompletionSource<CastContext>().also { tasks += it }.task
        }
        castPlayers = Mockito.mockConstruction(CastPlayer::class.java) { p, _ -> stubCast(p) }
        // A spy: each call is recorded in order and then runs for real.
        manager = Mockito.mockStatic(MediaManager::class.java) { inv: InvocationOnMock ->
            when (inv.method.name) {
                "setResumePoint" -> {
                    val item = inv.arguments[0] as MediaItem?
                    if (item != null) calls += Call.Save(item.mediaId, inv.arguments[1] as Long)
                    inv.callRealMethod()
                }
                "deleteResumePoint" -> {
                    val item = inv.arguments[0] as MediaItem?
                    if (item != null) calls += Call.Complete(item.mediaId)
                    inv.callRealMethod()
                }
                // Network side effects: recorded, never run.
                "scrobble" -> record(if (inv.arguments[1] as Boolean) "play" else "now", inv.arguments[0])
                "saveChronology" -> record("history", inv.arguments[0])
                "setLastPlayedTimestamp" -> record("lastPlayed", inv.arguments[0])
                "continuousPlay" -> record("continue", inv.arguments[0])
                else -> inv.callRealMethod()
            }
        }
    }

    private fun record(what: String, item: Any?): Any? {
        if (item is MediaItem) effects += "$what:${item.mediaId}"
        return null
    }

    private fun stubCast(p: CastPlayer) {
        Mockito.`when`(p.isCastSessionAvailable).thenReturn(false)
        Mockito.`when`(p.applicationLooper).thenReturn(Looper.getMainLooper())
        Mockito.`when`(p.availableCommands).thenReturn(Player.Commands.EMPTY)
        Mockito.`when`(p.isCommandAvailable(Player.COMMAND_CHANGE_MEDIA_ITEMS)).thenReturn(true)
        Mockito.`when`(p.currentTimeline).thenAnswer { StandInTimeline(castQueue, castFirstId) }
        Mockito.`when`(p.currentTracks).thenReturn(Tracks.EMPTY)
        Mockito.`when`(p.playbackParameters).thenReturn(PlaybackParameters.DEFAULT)
        Mockito.`when`(p.mediaMetadata).thenReturn(MediaMetadata.EMPTY)
        Mockito.`when`(p.playlistMetadata).thenReturn(MediaMetadata.EMPTY)
        Mockito.`when`(p.trackSelectionParameters).thenReturn(TrackSelectionParameters.DEFAULT)
        Mockito.`when`(p.audioAttributes).thenReturn(AudioAttributes.DEFAULT)
        Mockito.`when`(p.videoSize).thenReturn(VideoSize.UNKNOWN)
        Mockito.`when`(p.currentCues).thenReturn(CueGroup.EMPTY_TIME_ZERO)
        Mockito.`when`(p.deviceInfo).thenReturn(DeviceInfo.UNKNOWN)
        Mockito.`when`(p.surfaceSize).thenReturn(Size.UNKNOWN)
        Mockito.`when`(p.playbackState).thenReturn(Player.STATE_IDLE)
        Mockito.`when`(p.mediaItemCount).thenAnswer { castQueue.size }
        Mockito.`when`(p.getMediaItemAt(Mockito.anyInt())).thenAnswer { castQueue[it.arguments[0] as Int] }
        Mockito.`when`(p.currentMediaItemIndex).thenAnswer { castIndex }
        Mockito.`when`(p.currentMediaItem).thenAnswer { castQueue.getOrNull(castIndex) }
        Mockito.`when`(p.currentPosition).thenAnswer { castPos }
        Mockito.`when`(p.playWhenReady).thenAnswer { castPlaying }
        Mockito.`when`(p.isPlaying).thenAnswer { castPlaying }
        Mockito.doAnswer { castListeners += it.arguments[0] as Player.Listener; null }.`when`(p).addListener(any())
        Mockito.doAnswer { @Suppress("UNCHECKED_CAST") (it.arguments[0] as List<MediaItem>).also { items -> castLoaded = items }; null }
            .`when`(p).setMediaItems(any(), Mockito.anyInt(), Mockito.anyLong())
        // As without a session: the playlist cannot be changed, so the items stay in place.
        Mockito.doNothing().`when`(p).clearMediaItems()
    }

    @After
    fun tearDown() {
        controllers.forEach { runCatching { it.destroy() } }
        extraPlayers.forEach { runCatching { it.release() } }
        runCatching { manager.close() }; runCatching { castPlayers.close() }; runCatching { castContextStatic.close() }; runCatching { availability.close() }; runCatching { activeServer.close() }
        // The database, the preferences and the bookmark queues are shared by the whole suite: leave them empty.
        runCatching { drain() }
        runCatching { io { LibraryGraph.database.clearAllTables() } }
        App.getInstance().preferences.edit().clear().commit()
    }

    private fun castServiceListener(): Player.Listener = castListeners.last { it.javaClass.name.contains("BaseMediaService") }

    /** The service's listener on a real player, found through the player's own listener set (the service keeps none). */
    private fun serviceListenerOn(player: Player): Player.Listener {
        val field = generateSequence<Class<*>>(player.javaClass) { it.superclass }
            .firstNotNullOf { type -> type.declaredFields.firstOrNull { it.name == "listeners" } }
        val set = field.apply { isAccessible = true }.get(player)
        val holders = set.javaClass.getDeclaredField("listeners").apply { isAccessible = true }.get(set) as Iterable<*>
        return holders.map { h -> h!!.javaClass.getDeclaredField("listener").apply { isAccessible = true }.get(h) as Player.Listener }
            .last { it.javaClass.name.contains("BaseMediaService") }
    }

    private fun start(): Pair<MediaService, ExoPlayer> {
        val controller = Robolectric.buildService(MediaService::class.java).also { controllers += it }
        LibraryWork.withItsThreads { controller.create() } // the service reads the saved queue on a thread of its own
        tasks.last().setResult(mock()); ShadowLooper.idleMainLooper()
        val service = controller.get()
        val f = BaseMediaService::class.java.getDeclaredField("exoplayer").apply { isAccessible = true }
        return service to (f.get(service) as ExoPlayer)
    }

    private fun idle() = ShadowLooper.idleMainLooper()

    private fun <T> io(body: suspend () -> T): T = runBlocking(Dispatchers.IO) { body() }

    /** Everything queued in the real local order (saves, completions, recovery) has run. */
    private fun drain() = io { withTimeout(20_000) { ResumeBookmarkSync.local.enqueue(server) {}.join() } }

    /** The queue row is written by the repository's own executor: wait for the stored value, not for time. */
    private fun awaitRow(id: String, ms: Long): Long {
        val end = System.currentTimeMillis() + 5_000
        while (System.currentTimeMillis() < end) {
            val v = rowPosition(id)
            if (v == ms) return v
            Thread.sleep(20)
        }
        return rowPosition(id)
    }

    private fun rowPosition(id: String): Long = io { LibraryGraph.database.queueDao().getAllSimple(server).first { it.id == id }.playingChanged }

    /** The bookmark outbox row of [id] (the position to upload, or the tombstone of a completion), as stored in Room. */
    private fun outboxRow(id: String) = io {
        LibraryGraph.database.outboxDao().forServer(server).singleOrNull { it.operationId == LibraryGraph.bookmarkDeletion.key(id) }
    }

    private fun storedPosition(id: String): Long? = Preferences.resumePointForBookmark(server, id, id)?.position

    /** The local ExoPlayer holds [A, L] at index 1, position [p0]; then the hand-over to the Cast stand-in. */
    private fun handOver(service: MediaService, exo: ExoPlayer, p0: Long) {
        exo.setMediaItems(listOf(itemA, itemL), 1, p0); idle()
        service.onCastSessionAvailable(); idle()
        castQueue = listOf(itemA, itemL); castIndex = 1; castPos = p0 // the Cast player shows the queue after the load
    }

    /** A position as the Cast stand-in reports it: with the window uid of its queue. */
    private fun position(item: MediaItem, index: Int, positionMs: Long) =
        Player.PositionInfo(castFirstId + index, index, item, null, index, positionMs, positionMs, -1, -1)

    private fun savesOf(id: String) = calls.filterIsInstance<Call.Save>().filter { it.id == id }

    private fun castAutoCompletesL() {
        castServiceListener().onPositionDiscontinuity(
            position(itemL, 1, 780_000L),
            position(itemA, 2, 0L),
            Player.DISCONTINUITY_REASON_AUTO_TRANSITION)
        idle()
    }

    private fun castPlaysTo(p1: Long) {
        castPos = p1; castPlaying = true
        castServiceListener().onIsPlayingChanged(true)
        ShadowLooper.idleMainLooper(40, TimeUnit.SECONDS)
    }

    private fun savesAfterComplete(id: String): List<Long> {
        val completeAt = calls.indexOfFirst { it is Call.Complete && it.id == id }
        assertTrue("$id must have been completed", completeAt >= 0)
        return calls.drop(completeAt + 1).filterIsInstance<Call.Save>().filter { it.id == id }.map { it.ms }
    }

    // ---- what the outgoing player reports as it stops

    /** Its items carry the name of the hand-over that loaded them, which is renewed only after the stop. */
    @Test
    fun thePauseTheOutgoingPlayerReportsAsItStops_isStillSaved() {
        val (service, exo) = start()
        handOver(service, exo, 27_942)
        castQueue = castLoaded // as the Cast player gives them back, named
        castPos = 300_000
        Mockito.doAnswer { castServiceListener().onIsPlayingChanged(false); null }.`when`(castPlayers.constructed().last()).stop()
        calls.clear()
        service.onCastSessionUnavailable(); idle()
        assertEquals(listOf(300_000L), savesOf("L").map { it.ms })
    }

    // ---- 1. normal hand-over

    @Test
    fun normalCastToLocalHandOver_continuesFromTheCastPosition() {
        val (service, exo) = start()
        handOver(service, exo, 27_942)
        castPlaysTo(120_000)
        castPlaying = false
        service.onCastSessionUnavailable(); idle()
        assertEquals(1, exo.currentMediaItemIndex)
        assertEquals(120_000L, exo.currentPosition)
        assertEquals(120_000L, savesOf("L").lastOrNull()?.ms)
        assertTrue("the position the phone held before the hand-over must never be saved again", savesOf("L").none { it.ms == 27_942L })
        drain()
        assertEquals(120_000L, Preferences.getResumePoint("L"))
    }

    // ---- 2. abrupt disconnection (the Cast player reports a reset position and the same queue)

    @Test
    fun abruptCastDisconnection_keepsTheLastCastPosition() {
        val (service, exo) = start()
        handOver(service, exo, 27_942)
        castPlaysTo(120_000)
        castPos = 0; castPlaying = false // the connection is lost: the Cast player no longer knows where it was
        service.onCastSessionUnavailable(); idle()
        assertEquals(120_000L, savesOf("L").lastOrNull()?.ms)
        assertTrue(savesOf("L").none { it.ms == 27_942L || it.ms == 0L })
        drain()
        assertEquals(120_000L, storedPosition("L"))

        // Where the phone continues: the service loads the phone player from what the Cast player reports at the hand-over.
        // In this model the Cast player reports 0, so the phone starts at 0 while the stored resume point stays at the last
        // valid Cast position. Whether a real Cast player reports a reset position after an abrupt loss, and whether the
        // service should then prefer the stored position, is undecided; this asserts the current behaviour.
        assertEquals(1, exo.currentMediaItemIndex)
        assertEquals(0L, exo.currentPosition)
    }

    // ---- 3. Cast returns an empty queue; 8. the position is persisted; 9. it is restored after a restart

    @Test
    fun castReturningAnEmptyQueue_keepsTheLastCastPosition_persistsIt_andRestoresItAfterARestart() {
        val p0 = 27_942L; val p1 = 120_000L
        val (service, exo) = start()
        handOver(service, exo, p0)
        castPlaysTo(p1)
        castQueue = emptyList(); castIndex = 0; castPos = 0; castPlaying = false
        service.onCastSessionUnavailable(); idle()
        assertEquals("the last write of L must be the last known Cast position", p1, savesOf("L").lastOrNull()?.ms)
        assertTrue(savesOf("L").none { it.ms == p0 })

        // Persisted through the real path: the queue row, the resume store, the bookmark outbox row in Room.
        drain()
        assertEquals(p1, awaitRow("L", p1))
        assertEquals(p1, Preferences.getResumePoint("L"))
        assertEquals(p1, storedPosition("L"))
        val row = outboxRow("L")!!
        assertEquals(BookmarkPositionOutbox.KIND, row.kind)
        assertEquals(p1, com.google.gson.Gson().fromJson(row.payload, Preferences.ResumePoint::class.java).position)

        // Application restart: the service is destroyed and a new one starts over the same storage.
        controllers.last().destroy()
        start()
        drain()
        assertEquals("the outbox row survives the restart", p1,
            com.google.gson.Gson().fromJson(outboxRow("L")!!.payload, Preferences.ResumePoint::class.java).position)
        assertEquals(p1, MediaManager.resumePosition(io { LibraryGraph.database.queueDao().getLastPlayed(server) }))
        val items = mapOf("A" to itemA, "L" to itemL)
        val restored = SavedQueueSource(
            isSignedIn = { true },
            storedQueue = { io { LibraryGraph.database.queueDao().getAllSimple(server) } },
            lastPlayed = { io { LibraryGraph.database.queueDao().getLastPlayed(server) } },
            mapItems = { list -> list.map { items.getValue(it.id) } },
        ).load()!!
        assertEquals(1, restored.startIndex)
        assertEquals("L", restored.mediaItems[restored.startIndex].mediaId)
        assertEquals("playback resumes from the last Cast position", p1, restored.startPositionMs)
    }

    // ---- 4. Cast returns a different queue or index

    @Test
    fun castReturningADifferentQueue_savesTheItemLeftAtItsCastPosition_notItsOldPhonePosition() {
        val (service, exo) = start()
        handOver(service, exo, 27_942)
        castPlaysTo(120_000)
        castQueue = listOf(itemA); castIndex = 0; castPos = 5_000; castPlaying = false // the user changed the track on the Cast device
        service.onCastSessionUnavailable(); idle()
        assertEquals(0, exo.currentMediaItemIndex)
        assertEquals(5_000L, exo.currentPosition)
        assertTrue("L's last save is its Cast position; got ${savesOf("L").map { it.ms }}", savesOf("L").lastOrNull()?.ms == 120_000L)
        assertTrue(savesOf("L").none { it.ms == 27_942L })
        drain()
        assertEquals(120_000L, storedPosition("L"))
    }

    @Test
    fun castReturningTheSameQueueAtAnotherIndex_doesNotSaveTheStalePhonePosition() {
        val (service, exo) = start()
        handOver(service, exo, 27_942)
        castQueue = listOf(itemA, itemL); castIndex = 0; castPos = 30_000
        service.onCastSessionUnavailable(); idle()
        assertTrue("got ${savesOf("L").map { it.ms }}", savesOf("L").isEmpty())
        assertTrue("got ${savesOf("A").map { it.ms }}", savesOf("A").none { it.ms == 27_942L })
    }

    @Test
    fun handBackAtTheSameIndex_savesNothingForTheItem() {
        val (service, exo) = start()
        handOver(service, exo, 27_942)
        castPos = 60_000
        service.onCastSessionUnavailable(); idle()
        assertTrue("got ${savesOf("L").map { it.ms }}", savesOf("L").isEmpty())
    }

    // ---- a player that can be emptied holds no queue after a hand-over, so nothing it reports later can be stale

    private class Discontinuities : Player.Listener {
        val seen = mutableListOf<Triple<Player.PositionInfo, Player.PositionInfo, Int>>()
        override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) {
            seen += Triple(oldPosition, newPosition, reason)
        }
    }

    @Test
    fun thePlayerLeftByAHandOverHoldsNoItems_andTheCastPlayerIsEmptiedAtTheHandBack() {
        val (service, exo) = start()
        handOver(service, exo, 27_942)
        assertEquals("the idle phone player gives up its queue", 0, exo.mediaItemCount)
        val cast = castPlayers.constructed().last()
        Mockito.verify(cast, Mockito.never()).clearMediaItems()
        service.onCastSessionUnavailable(); idle()
        Mockito.verify(cast).clearMediaItems()
        assertEquals(2, exo.mediaItemCount) // the phone player holds the Cast queue again
    }

    @Test
    fun loadingTheCastQueueIntoThePhonePlayer_reportsNoRemovedItem_whenListenersRun() {
        val (service, exo) = start()
        val recorder = Discontinuities().also { exo.addListener(it) }
        handOver(service, exo, 27_942)
        recorder.seen.clear()
        castQueue = listOf(itemR); castIndex = 0; castPos = 5_000
        service.onCastSessionUnavailable()
        idle(); ShadowLooper.idleMainLooper(10, TimeUnit.SECONDS) // anything delivered later is delivered by now
        assertTrue("the phone player had no item to report as removed; got ${recorder.seen.map { it.first.mediaItem?.mediaId }}",
            recorder.seen.none { it.first.mediaItem != null })
        assertTrue(savesOf("L").none { it.ms == 27_942L })
    }

    @Test
    fun whatTheClearReports_deliveredAfterTheHandOverReturned_savesNothing() {
        val (service, exo) = start()
        val recorder = Discontinuities().also { exo.addListener(it) }
        handOver(service, exo, 27_942)
        val removals = recorder.seen.filter { it.third == Player.DISCONTINUITY_REASON_REMOVE && it.first.mediaItem?.mediaId == "L" }
        assertTrue("the real phone player reports the removal of L at the hand-over", removals.isNotEmpty())
        val before = calls.size
        // The same callbacks, delivered late (after setPlayer returned), reach a player that is not current.
        removals.forEach { serviceListenerOn(exo).onPositionDiscontinuity(it.first, it.second, it.third) }
        serviceListenerOn(exo).onIsPlayingChanged(false)
        assertEquals("a late callback of the outgoing phone player saves nothing", before, calls.size)
    }

    // ---- 5. the REMOVE discontinuity callback, driven directly

    private fun removeOf(item: MediaItem, positionMs: Long) = listOf(position(item, 1, positionMs), position(itemA, 0, 0L))

    @Test
    fun removeDiscontinuity_ofAPlayerThatIsNotCurrent_savesNothing_ofTheCurrentPlayerSaves() {
        val (service, exo) = start()
        handOver(service, exo, 27_942) // Cast is current
        val before = calls.size
        val (old, new) = removeOf(itemL, 27_942)
        serviceListenerOn(exo).onPositionDiscontinuity(old, new, Player.DISCONTINUITY_REASON_REMOVE)
        assertEquals("the idle phone player's REMOVE must not save", before, calls.size)

        val (castOld, castNew) = removeOf(itemL, 90_000)
        castServiceListener().onPositionDiscontinuity(castOld, castNew, Player.DISCONTINUITY_REASON_REMOVE)
        assertEquals("the current player's REMOVE still saves", 90_000L, savesOf("L").last().ms)
    }

    // ---- 6. the pause callback during player replacement

    @Test
    fun pauseOfAPlayerThatIsNotCurrent_savesNothing_andOfTheCurrentPlayerStillSaves() {
        val (service, exo) = start()
        handOver(service, exo, 27_942) // Cast is current; the phone's ExoPlayer holds the stale queue at 27 942
        val before = calls.size
        serviceListenerOn(exo).onIsPlayingChanged(false) // the idle phone player reports a pause
        assertEquals("the outgoing phone player must not save", before, calls.size)

        castPos = 90_000
        castServiceListener().onIsPlayingChanged(false) // the current (Cast) player pauses
        assertEquals(90_000L, savesOf("L").last().ms)

        service.onCastSessionUnavailable(); idle()
        val afterHandBack = calls.size
        castServiceListener().onIsPlayingChanged(false) // the Cast player, now not current, reports a pause
        assertEquals("a Cast pause after the hand-back must not save", afterHandBack, calls.size)
    }

    // ---- 7. the latest valid position is preserved

    @Test
    fun theLatestCastPositionIsTheOneKept() {
        val (service, exo) = start()
        handOver(service, exo, 27_942)
        castPlaysTo(120_000)
        castPlaysTo(150_000)
        castPlaying = false
        service.onCastSessionUnavailable(); idle()
        assertEquals(150_000L, savesOf("L").lastOrNull()?.ms)
        drain()
        assertEquals(150_000L, storedPosition("L"))
        assertEquals(150_000L, exo.currentPosition)
    }

    // ---- 10. a completed item's bookmark stays deleted

    @Test
    fun aCompletedItemsBookmarkStaysDeleted_afterTheHandBack() {
        val (service, exo) = start()
        handOver(service, exo, 27_942)
        castAutoCompletesL()
        castQueue = listOf(itemR); castIndex = 0; castPos = 5_000
        service.onCastSessionUnavailable(); idle()
        assertTrue("no save of L may follow its completion; got ${savesAfterComplete("L")}", savesAfterComplete("L").isEmpty())
        drain()
        // The real storage: no resume point, a deletion row (not a position) in the bookmark outbox, not offered to continue.
        assertEquals(0L, Preferences.getResumePoint("L"))
        assertNull(storedPosition("L"))
        assertEquals(BookmarkDeletionOutbox.KIND, outboxRow("L")!!.kind)
        assertTrue(Preferences.getContinueListening().none { it.id == "L" })
    }

    // ---- 11. a legitimate new playback session of the same item creates a new bookmark

    @Test
    fun aNewPlaybackSessionOfACompletedItem_savesItsNewPosition() {
        val (service, exo) = start()
        handOver(service, exo, 27_942)
        castAutoCompletesL()
        service.onCastSessionUnavailable(); idle() // back on the phone; the Cast queue is still [A, L]
        drain()
        assertEquals(BookmarkDeletionOutbox.KIND, outboxRow("L")!!.kind)
        // The user plays L again on the phone (a new listening session) and pauses at 50 000.
        exo.setMediaItems(listOf(itemL), 0, 50_000); idle()
        serviceListenerOn(exo).onIsPlayingChanged(true)
        serviceListenerOn(exo).onIsPlayingChanged(false)
        assertEquals(50_000L, savesOf("L").last().ms)
        drain()
        assertEquals(50_000L, Preferences.getResumePoint("L"))
        val row = outboxRow("L")!!
        assertEquals("the new position replaces the deletion", BookmarkPositionOutbox.KIND, row.kind)
        assertEquals(50_000L, com.google.gson.Gson().fromJson(row.payload, Preferences.ResumePoint::class.java).position)
    }

    // ---- 12. local playback does not regress

    @Test
    fun localPlayback_trackChangeAndPauseStillSave() {
        val (_, exo) = start()
        exo.setMediaItems(listOf(itemA, itemL), 1, 40_000); idle()
        exo.seekToDefaultPosition(0); idle() // a user skip from L (index 1) to A (index 0): SEEK, index changes
        assertEquals("track change saves the item left", 40_000L, savesOf("L").lastOrNull()?.ms)
        assertEquals(40_000L, awaitRow("L", 40_000))
        drain()
        assertEquals(40_000L, Preferences.getResumePoint("L"))

        exo.seekTo(25_000)
        serviceListenerOn(exo).onIsPlayingChanged(true)
        serviceListenerOn(exo).onIsPlayingChanged(false)
        assertEquals("pause saves the current item", 25_000L, savesOf("A").last().ms)
    }

    // ---- 13. UPnP: the hand-over takes the same setPlayer path

    @Test
    fun upnpStyleHandOverAndBack_doesNotSaveTheStaleItem() {
        val (service, exo) = start()
        val other = ExoPlayer.Builder(ApplicationProvider.getApplicationContext<Context>()).build().also { extraPlayers += it }
        exo.setMediaItems(listOf(itemA, itemL), 1, 27_942); idle()
        service.initializePlayerListener(other)
        service.setPlayer(exo, other); idle() // the renderer takes over, as for a UPnP renderer
        other.setMediaItems(listOf(itemR)); idle() // the renderer's queue is replaced (radio)
        val before = calls.size
        service.setPlayer(other, exo); idle() // the hand-back loads [R] into the idle phone player
        val after = calls.drop(before).filterIsInstance<Call.Save>().filter { it.id == "L" }
        assertTrue("the idle phone player's REMOVE of L must not be saved; got ${after.map { it.ms }}", after.isEmpty())
    }

    // ---- 14. a later Cast session: the Cast player still holds the item of the earlier one

    private data class Stored(val row: Long, val resume: Long, val offered: Long?, val outbox: Pair<String, String?>?)

    private fun storedOfL(): Stored {
        drain()
        return Stored(rowPosition("L"), Preferences.getResumePoint("L"), storedPosition("L"),
            outboxRow("L")?.let { it.kind to it.payload })
    }

    /** A first Cast session on L and the hand-back, which cannot empty the Cast player; then L goes on, on the phone. */
    private fun afterAFirstCastSession(): Pair<MediaService, ExoPlayer> {
        val (service, exo) = start()
        handOver(service, exo, 27_942)
        castPlaysTo(120_000); castPlaying = false
        service.onCastSessionUnavailable(); idle()
        assertEquals("the Cast player keeps its items", listOf(itemA, itemL), castQueue)
        exo.seekTo(200_000); idle()
        serviceListenerOn(exo).onIsPlayingChanged(false)
        assertEquals(200_000L, awaitRow("L", 200_000))
        return service to exo
    }

    private fun secondCastSession(service: MediaService) { service.onCastSessionAvailable(); idle() }

    private fun castReportsRemoval(item: MediaItem, positionMs: Long) {
        val (old, new) = removeOf(item, positionMs)
        castServiceListener().onPositionDiscontinuity(old, new, Player.DISCONTINUITY_REASON_REMOVE)
        idle()
    }

    private fun assertLateRemovalChangesNothing(positionMs: Long) {
        val (service, _) = afterAFirstCastSession()
        secondCastSession(service)
        val stored = storedOfL()
        val before = calls.size
        castReportsRemoval(itemL, positionMs)
        assertEquals("the removal of the left-over item saves nothing", before, calls.size)
        assertEquals(stored, storedOfL())
    }

    @Test
    fun aLeftOverItemReportedRemovedAtTheStart_changesNothing() = assertLateRemovalChangesNothing(0)

    @Test
    fun aLeftOverItemReportedRemovedAtALaterPosition_changesNothing() = assertLateRemovalChangesNothing(500_000)

    @Test
    fun aBookmarkDeletedOnThePhoneBetweenTwoCastSessions_staysDeleted() {
        val (service, exo) = afterAFirstCastSession()
        serviceListenerOn(exo).onPlaybackStateChanged(Player.STATE_ENDED) // L, the last of the queue, ends on the phone
        idle()
        val completed = storedOfL()
        assertEquals(BookmarkDeletionOutbox.KIND, completed.outbox!!.first)
        secondCastSession(service)
        val before = calls.size
        castReportsRemoval(itemL, 500_000)
        val stored = storedOfL()
        assertEquals("the deletion of the bookmark stays queued", completed.outbox, stored.outbox)
        assertEquals(completed.row, stored.row)
        assertEquals(before, calls.size)
    }

    @Test
    fun afterTheLeftOverRemoval_removalsInTheSecondSessionSaveAgain() {
        val (service, _) = afterAFirstCastSession()
        secondCastSession(service)
        val before = calls.size
        castReportsRemoval(itemL, 500_000)
        assertEquals(before, calls.size)
        castReportsRemoval(itemA, 33_000)
        assertEquals(33_000L, savesOf("A").last().ms)
        castReportsRemoval(itemL, 400_000) // L played again in this session and removed a second time
        assertEquals(400_000L, savesOf("L").last().ms)
        assertEquals(400_000L, awaitRow("L", 400_000))
        assertEquals(400_000L, storedOfL().offered)
    }

    @Test
    fun aLeftOverItemReportedRemovedWhileTheQueueLoads_savesNothing_andALaterRemovalSaves() {
        val (service, _) = afterAFirstCastSession()
        var reported = false
        Mockito.doAnswer { reported = true; castReportsRemoval(itemL, 500_000); null }
            .`when`(castPlayers.constructed().last()).setMediaItems(any(), Mockito.anyInt(), Mockito.anyLong())
        val before = savesOf("L").size
        secondCastSession(service)
        assertTrue(reported)
        assertEquals(before, savesOf("L").size)
        castReportsRemoval(itemL, 400_000)
        assertEquals(400_000L, savesOf("L").last().ms)
    }

    @Test
    fun aLeftOverItemNeverReportedRemoved_isNotSavedUntilTheNextHandOver() {
        val (service, exo) = afterAFirstCastSession()
        secondCastSession(service)
        val before = savesOf("L").size
        castPos = 210_000
        castServiceListener().onIsPlayingChanged(false)
        castServiceListener().onPositionDiscontinuity(
            position(itemL, 1, 220_000), position(itemA, 0, 0), Player.DISCONTINUITY_REASON_SEEK)
        assertEquals(before, savesOf("L").size)
        castReportsRemoval(itemA, 33_000)
        assertEquals("another item saves", 33_000L, savesOf("A").last().ms)
        service.onCastSessionUnavailable(); idle()
        exo.seekTo(1, 240_000); idle()
        serviceListenerOn(exo).onIsPlayingChanged(false)
        assertEquals(240_000L, savesOf("L").last().ms)
    }

    // ---- 15. the item a Cast player still shows from an earlier session is never saved

    private fun phoneCompletesL(exo: ExoPlayer) { serviceListenerOn(exo).onPlaybackStateChanged(Player.STATE_ENDED); idle() }

    /** L finishes on the phone between two Cast sessions, and the person goes on with another song there. */
    private fun completedBetweenSessions(): MediaService {
        val (service, exo) = afterAFirstCastSession()
        phoneCompletesL(exo)
        exo.setMediaItems(listOf(itemA), 0, 1_000); idle()
        drain()
        assertEquals(BookmarkDeletionOutbox.KIND, outboxRow("L")!!.kind)
        return service
    }

    private fun assertLStaysDeleted() {
        val late = savesAfterComplete("L").filter { it != 0L }
        drain()
        assertEquals("saves of L after its completion", emptyList<Long>(), late)
        assertEquals(BookmarkDeletionOutbox.KIND, outboxRow("L")!!.kind)
    }

    private fun castPauses(positionMs: Long) {
        castPos = positionMs; castPlaying = false
        castServiceListener().onIsPlayingChanged(false); idle()
    }

    private fun castPlaysForAWhile(positionMs: Long) {
        castPlaysTo(positionMs)
        castPlaying = false
    }

    @Test
    fun aPauseOfTheHeldItemBeforeItsRemoval_keepsItsBookmarkDeleted() {
        val service = completedBetweenSessions()
        secondCastSession(service)
        castPauses(500_000)
        castReportsRemoval(itemL, 500_000)
        assertLStaysDeleted()
    }

    @Test
    fun aRemovalOfTheHeldItemThenAPause_keepsItsBookmarkDeleted() {
        val service = completedBetweenSessions()
        secondCastSession(service)
        castReportsRemoval(itemL, 500_000)
        castQueue = listOf(itemA); castIndex = 0; castFirstId = 11
        castPauses(1_000)
        assertLStaysDeleted()
    }

    @Test
    fun thePeriodicSaveOfTheHeldItem_keepsItsBookmarkDeleted() {
        val service = completedBetweenSessions()
        secondCastSession(service)
        castPlaysForAWhile(500_000)
        castReportsRemoval(itemL, 500_000)
        assertLStaysDeleted()
    }

    @Test
    fun theHeldItemDoesNotLowerANewerPhonePosition() {
        val (service, exo) = afterAFirstCastSession()
        exo.seekTo(600_000); idle()
        serviceListenerOn(exo).onIsPlayingChanged(false)
        assertEquals(600_000L, awaitRow("L", 600_000))
        secondCastSession(service)
        val stored = storedOfL()
        val before = calls.size
        castPauses(500_000)
        castPlaysForAWhile(500_000)
        service.onTaskRemoved(null)
        castReportsRemoval(itemL, 500_000)
        assertEquals(before, calls.size)
        assertEquals(stored, storedOfL())
    }

    @Test
    fun aSongCastAgainUnderTheSameIds_isSavedOnceItsOldRemovalIsReported() {
        val (service, _) = afterAFirstCastSession()
        secondCastSession(service)
        castReportsRemoval(itemL, 500_000)
        castPauses(210_000)
        assertEquals("pause", 210_000L, savesOf("L").last().ms)
        castPlaysForAWhile(220_000)
        assertEquals("periodic", 220_000L, savesOf("L").last().ms)
        castReportsRemoval(itemL, 230_000)
        assertEquals("removal", 230_000L, savesOf("L").last().ms)
    }

    @Test
    fun anEmptyQueueHandedOver_keepsSavingWhatTheReceiverPlays() {
        val (service, _) = start()
        castQueue = listOf(itemA, itemL); castIndex = 1
        service.onCastSessionAvailable(); idle()
        castPauses(100_000)
        assertEquals(100_000L, savesOf("L").last().ms)
        castReportsRemoval(itemL, 130_000)
        assertEquals(130_000L, savesOf("L").last().ms)
    }

    @Test
    fun aWindowIdUsedAgainByAnotherSong_savesThatSong() {
        val (service, _) = afterAFirstCastSession()
        secondCastSession(service)
        castQueue = listOf(itemA, itemM) // the same ids, another song at L's
        castPauses(44_000)
        assertEquals(44_000L, savesOf("M").lastOrNull()?.ms)
        castReportsRemoval(itemM, 55_000)
        assertEquals(55_000L, savesOf("M").last().ms)
    }

    // ---- 16. a finished item stays finished through hand-overs, until it is played again

    /** L, last of the queue, ends on a renderer (a second ExoPlayer); playback comes home paused at [endMs]. */
    private fun finishedOnARenderer(endMs: Long): Pair<MediaService, ExoPlayer> {
        val (service, exo) = start()
        val renderer = ExoPlayer.Builder(ApplicationProvider.getApplicationContext<Context>()).build().also { extraPlayers += it }
        exo.setMediaItems(listOf(itemA, itemL), 1, 27_942); idle()
        service.initializePlayerListener(renderer)
        service.setPlayer(exo, renderer); idle()
        renderer.seekTo(1, endMs); idle()
        serviceListenerOn(renderer).onPlaybackStateChanged(Player.STATE_ENDED); idle()
        service.setPlayer(renderer, exo); exo.playWhenReady = false; idle()
        assertEquals(endMs, exo.currentPosition)
        return service to exo
    }

    @Test
    fun aSongFinishedOnARenderer_staysDeletedWhenAnotherQueueStarts_andSavesWhenPlayedAgain() {
        val (_, exo) = finishedOnARenderer(798_000)
        exo.setMediaItems(listOf(itemR), 0, 0); idle()
        assertLStaysDeleted()
        exo.setMediaItems(listOf(itemL), 0, 50_000); idle()
        serviceListenerOn(exo).onIsPlayingChanged(true)
        serviceListenerOn(exo).onIsPlayingChanged(false)
        assertEquals(50_000L, savesOf("L").last().ms)
    }

    @Test
    fun aSongFinishedOnARenderer_staysDeletedWhenTheAppIsSwipedAway() {
        val (service, _) = finishedOnARenderer(798_000)
        service.onTaskRemoved(null); idle()
        assertLStaysDeleted()
    }

    @Test
    fun aSongFinishedOnThePhone_staysDeletedWhenCastConnectsWithoutPlaying_andSavesWhenPlayedAgain() {
        val (service, exo) = start()
        exo.setMediaItems(listOf(itemA, itemL), 1, 798_000); idle()
        phoneCompletesL(exo)
        service.onCastSessionAvailable(); idle()
        castQueue = listOf(itemA, itemL); castIndex = 1; castPos = 798_000
        castReportsRemoval(itemL, 798_000)
        assertLStaysDeleted()
        castPlaysForAWhile(10_000)
        assertEquals(10_000L, savesOf("L").last().ms)
    }

    @Test
    fun aFinishedSongStaysDeletedThroughWhatACastPlayerReportsAboutItsHeldCopy() {
        val (service, exo) = afterAFirstCastSession()
        phoneCompletesL(exo)
        secondCastSession(service)
        castPlaysForAWhile(500_000) // the receiver goes on with the old copy
        castReportsRemoval(itemL, 500_000)
        castFirstId = 11 // the queue of the phone shows, at L's end
        castPauses(798_000)
        assertLStaysDeleted()
    }

    @Test
    fun aSongFinishedOnARenderer_staysDeletedWhenCastTakesOverFromIt() {
        val (service, exo) = start()
        val renderer = answeringRenderer()
        exo.setMediaItems(listOf(itemA, itemL), 1, 798_000); idle()
        service.initializePlayerListener(renderer)
        service.setPlayer(exo, renderer); idle()
        serviceListenerOn(renderer).onPlaybackStateChanged(Player.STATE_ENDED); idle()
        service.onCastSessionAvailable(); idle()
        // The emptied renderer says it ended, on its own thread: wait for that before going on.
        val end = System.currentTimeMillis() + 5_000
        while (renderer.playbackState != Player.STATE_ENDED && System.currentTimeMillis() < end) {
            Thread.sleep(20); idle()
        }
        assertEquals(Player.STATE_ENDED, renderer.playbackState)
        castQueue = listOf(itemA, itemL); castIndex = 1
        castPauses(798_000)
        assertLStaysDeleted()
        renderer.release()
    }

    /** A real [UpnpPlayer] whose renderer accepts every request, so it has no error to report. */
    private fun answeringRenderer(): UpnpPlayer {
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body("<s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\"><s:Body/></s:Envelope>".toResponseBody())
                .build()
        }.build()
        return UpnpPlayer(UpnpControlPoint(client), device(), Looper.getMainLooper())
    }

    @Test
    fun aPauseAtTheEndOfTheQueue_stillSavesTheStart() {
        val (service, exo) = start()
        exo.setMediaItems(listOf(itemA, itemL), 1, 798_000); idle()
        service.onCastSessionAvailable(); idle()
        castQueue = listOf(itemA, itemL); castIndex = 1; castPos = 800_000
        Mockito.`when`(castPlayers.constructed().last().playbackState).thenReturn(Player.STATE_ENDED)
        castServiceListener().onPlaybackStateChanged(Player.STATE_ENDED); idle()
        castServiceListener().onIsPlayingChanged(false); idle()
        assertEquals(0L, savesOf("L").last().ms)
    }

    // ---- 17. hand-overs between Cast and a renderer, through the route callbacks

    private fun device() = UpnpDevice("uuid:r", "Renderer", "m", "m",
        mapOf(UpnpDevice.AV_TRANSPORT to "http://127.0.0.1:9/avt"), "http://127.0.0.1:9/description.xml")

    private fun startWithRenderers(): Triple<MediaService, ExoPlayer, UpnpRouteProvider.SelectionListener> {
        App.getInstance().preferences.edit().putBoolean(Preferences.UPNP_ENABLED, true).commit()
        val (service, exo) = start()
        val provider = BaseMediaService::class.java.getDeclaredField("upnpRouteProvider")
            .apply { isAccessible = true }.get(service) as UpnpRouteProvider
        return Triple(service, exo, provider.selectionListener!!)
    }

    private fun queueGivenToCast(): List<String> {
        val queue = org.mockito.kotlin.argumentCaptor<List<MediaItem>>()
        Mockito.verify(castPlayers.constructed().last(), Mockito.atLeastOnce())
            .setMediaItems(queue.capture(), Mockito.anyInt(), Mockito.anyLong())
        return queue.lastValue.map { it.mediaId }
    }

    private fun idsOf(player: Player) = (0 until player.mediaItemCount).map { player.getMediaItemAt(it).mediaId }

    @Test
    fun castTakingOverFromARenderer_getsItsQueue_staysWhenTheRendererIsLeft_andReturnsToThePhone() {
        val (service, exo, routes) = startWithRenderers()
        exo.setMediaItems(listOf(itemA, itemL), 1, 27_942); idle()
        val device = device()
        routes.onRendererSelected(device); idle()
        assertTrue(service.livePlayer() is UpnpPlayer)
        service.onCastSessionAvailable(); idle()
        assertEquals(listOf("A", "L"), queueGivenToCast())
        val cast = castPlayers.constructed().last()
        castQueue = listOf(itemA, itemL); castIndex = 1; castPos = 60_000
        routes.onRendererUnselected(device); idle()
        assertTrue("Cast stays the session's player", service.livePlayer() === cast)
        service.onCastSessionUnavailable(); idle()
        assertTrue(service.livePlayer() === exo)
        assertEquals(listOf("A", "L"), idsOf(exo))
    }

    @Test
    fun aRendererSelectedFromCast_staysWhenTheCastSessionEnds_andReturnsToThePhonePaused() {
        val (service, exo, routes) = startWithRenderers()
        handOver(service, exo, 27_942)
        val device = device()
        routes.onRendererSelected(device); idle()
        val renderer = service.livePlayer()
        assertTrue(renderer is UpnpPlayer)
        service.onCastSessionUnavailable(); idle()
        assertTrue("the renderer stays the session's player", service.livePlayer() === renderer)
        exo.playWhenReady = true
        routes.onRendererUnselected(device); idle()
        assertTrue(service.livePlayer() === exo)
        assertEquals(listOf("A", "L"), idsOf(exo))
        assertTrue(!exo.playWhenReady)
    }

    @Test
    fun turningRenderersOffWhileCastPlays_leavesCastAsTheSessionsPlayer() {
        val (service, exo, routes) = startWithRenderers()
        exo.setMediaItems(listOf(itemA, itemL), 1, 27_942); idle()
        routes.onRendererSelected(device()); idle()
        service.onCastSessionAvailable(); idle()
        App.getInstance().preferences.edit().putBoolean(Preferences.UPNP_ENABLED, false).commit(); idle()
        assertTrue(service.livePlayer() === castPlayers.constructed().last())
    }

    // ---- 18. a Cast player that still shows the whole queue it had before: nothing about it is recorded or sent

    /**
     * A Cast session on [L, M] and the hand-back, which cannot empty the Cast player. On the phone L then goes on to
     * 600 000 and M, the last song, is finished; the person starts A, the queue the next session is given.
     */
    private fun afterACastSessionOnLAndM(): Pair<MediaService, ExoPlayer> {
        val (service, exo) = start()
        io { LibraryGraph.database.queueDao().insertAll(listOf(Queue("M", 2, 0, 0, null, server))) }
        exo.setMediaItems(listOf(itemL, itemM), 0, 27_942); idle()
        service.onCastSessionAvailable(); idle()
        castQueue = listOf(itemL, itemM); castIndex = 0
        castPlaysTo(120_000); castPlaying = false
        service.onCastSessionUnavailable(); idle()
        exo.seekTo(600_000); idle()
        serviceListenerOn(exo).onIsPlayingChanged(false)
        assertEquals(600_000L, awaitRow("L", 600_000))
        exo.seekTo(1, 799_000); idle()
        serviceListenerOn(exo).onPlaybackStateChanged(Player.STATE_ENDED); idle()
        exo.setMediaItems(listOf(itemA), 0, 1_000); idle()
        drain()
        assertEquals(BookmarkDeletionOutbox.KIND, outboxRow("M")!!.kind)
        effects.clear()
        return service to exo
    }

    /** The receiver answers: the Cast player shows [items], the queue it was given, under window ids of its own. */
    private fun castShowsTheNewQueue(vararg items: MediaItem) {
        castQueue = items.toList(); castIndex = 0; castFirstId = 11
    }

    private fun castReports(old: Player.PositionInfo, new: Player.PositionInfo, reason: Int) {
        castServiceListener().onPositionDiscontinuity(old, new, reason); idle()
    }

    @Test
    fun theReceiverEndingOneHeldItemAndStartingAnother_recordsNothing() {
        val (service, _) = afterACastSessionOnLAndM()
        secondCastSession(service)
        val stored = storedOfL()
        assertEquals(600_000L, stored.offered)
        assertEquals(BookmarkPositionOutbox.KIND, stored.outbox!!.first)
        val before = calls.size
        castIndex = 1
        castReports(position(itemL, 0, 780_000), position(itemM, 1, 0), Player.DISCONTINUITY_REASON_AUTO_TRANSITION)
        castServiceListener().onMediaItemTransition(itemM, Player.MEDIA_ITEM_TRANSITION_REASON_AUTO); idle()
        assertEquals(emptyList<String>(), effects)
        assertEquals("no save and no completion", before, calls.size)
        assertEquals("the newer phone position and its bookmark row stay", stored, storedOfL())
    }

    private fun assertNothingIsRecordedForM(service: MediaService) {
        val saves = savesOf("M").size
        val deletion = outboxRow("M")!!.let { it.kind to it.payload }
        castPauses(500_000)
        castPlaysForAWhile(500_000) // the periodic save
        castReports(position(itemM, 1, 500_000), position(itemL, 0, 0), Player.DISCONTINUITY_REASON_SEEK) // an item change
        service.onTaskRemoved(null); idle()
        drain()
        assertEquals("saves of M", saves, savesOf("M").size)
        assertEquals("M stays deleted", deletion, outboxRow("M")!!.let { it.kind to it.payload })
        assertEquals(emptyList<String>(), effects)
    }

    @Test
    fun anotherSongOfTheEarlierQueueShownAtTheHandOver_isNotSaved() {
        val (service, _) = afterACastSessionOnLAndM()
        castIndex = 1
        secondCastSession(service)
        assertNothingIsRecordedForM(service)
    }

    @Test
    fun anotherSongOfTheEarlierQueueShownOnlyAfterTheHandOver_isNotSaved() {
        val (service, _) = afterACastSessionOnLAndM()
        secondCastSession(service)
        castIndex = 1
        assertNothingIsRecordedForM(service)
    }

    @Test
    fun anAutoTransitionFromAHeldItemToTheNewQueue_recordsNothingForTheHeldItem() {
        val (service, _) = afterACastSessionOnLAndM()
        secondCastSession(service)
        val stored = storedOfL()
        val before = calls.size
        val left = position(itemL, 0, 780_000)
        castShowsTheNewQueue(itemA) // the removal of the old queue is not reported yet
        castReports(left, position(itemA, 0, 0), Player.DISCONTINUITY_REASON_AUTO_TRANSITION)
        castServiceListener().onMediaItemTransition(itemA, Player.MEDIA_ITEM_TRANSITION_REASON_AUTO); idle()
        assertEquals("only the new item is recorded", listOf("lastPlayed:A"), effects)
        assertEquals(before, calls.size)
        assertEquals(stored, storedOfL())
        castPauses(44_000)
        assertEquals("the new item saves", 44_000L, savesOf("A").lastOrNull()?.ms)
    }

    @Test
    fun theLastItemOfTheEarlierQueueEnding_completesNothing_andTheFinishedSongStaysFinished() {
        val (service, exo) = afterAFirstCastSession() // the Cast player keeps [A, L]
        exo.setMediaItems(listOf(itemM), 0, 799_000); idle()
        serviceListenerOn(exo).onPlaybackStateChanged(Player.STATE_ENDED); idle() // M is what really finished
        secondCastSession(service) // M, at its end, is the queue handed over
        val stored = storedOfL()
        val before = calls.size
        effects.clear()
        Mockito.`when`(castPlayers.constructed().last().mediaMetadata).thenReturn(itemL.mediaMetadata)
        castServiceListener().onPlaybackStateChanged(Player.STATE_ENDED); idle()
        assertEquals(emptyList<String>(), effects)
        assertEquals("no completion", before, calls.size)
        assertEquals(stored, storedOfL())
        castShowsTheNewQueue(itemM)
        val saves = savesOf("M").size
        castPauses(800_000)
        assertEquals("M is still the finished song", saves, savesOf("M").size)
    }

    @Test
    fun aSkipFromOneHeldItemToAnother_countsNoPlay() {
        val (service, _) = afterACastSessionOnLAndM()
        secondCastSession(service)
        val before = calls.size
        castReports(position(itemL, 0, 500_000), position(itemM, 1, 0), Player.DISCONTINUITY_REASON_SEEK)
        assertEquals(emptyList<String>(), effects)
        assertEquals(before, calls.size)
    }

    @Test
    fun aPlayerThatIsNotTheSessions_completesAndCountsNothing() {
        val (service, exo) = start()
        handOver(service, exo, 27_942) // Cast is current
        val other = ExoPlayer.Builder(ApplicationProvider.getApplicationContext<Context>()).build().also { extraPlayers += it }
        other.setMediaItems(listOf(itemL), 0, 500_000); idle()
        service.initializePlayerListener(other)
        val listener = serviceListenerOn(other)
        val before = calls.size
        effects.clear()
        listener.onPositionDiscontinuity(position(itemL, 0, 780_000), position(itemM, 1, 0), Player.DISCONTINUITY_REASON_AUTO_TRANSITION)
        listener.onPositionDiscontinuity(position(itemL, 0, 500_000), position(itemM, 1, 0), Player.DISCONTINUITY_REASON_SEEK)
        listener.onPlaybackStateChanged(Player.STATE_ENDED)
        idle()
        assertEquals(emptyList<String>(), effects)
        assertEquals(emptyList<String?>(), calls.drop(before).filterIsInstance<Call.Complete>().map { it.id })
    }

    @Test
    fun aHeldItemPlaying_sendsNoNowPlaying_andTheSameSongInTheNewQueueDoes() {
        val (service, _) = afterACastSessionOnLAndM()
        secondCastSession(service)
        castPlaying = true
        castServiceListener().onIsPlayingChanged(true)
        assertEquals(emptyList<String>(), effects)
        castShowsTheNewQueue(itemL) // at once: the notice for the held item must not count as sent
        castServiceListener().onIsPlayingChanged(true)
        assertEquals(listOf("now:L"), effects)
    }

    @Test
    fun theTracksOfAHeldItem_sendNoNowPlayingAndFetchNoContinuePlay() {
        val (service, _) = afterACastSessionOnLAndM()
        Mockito.`when`(castPlayers.constructed().last().nextMediaItemIndex).thenReturn(C.INDEX_UNSET)
        secondCastSession(service)
        effects.clear()
        castServiceListener().onTracksChanged(Tracks.EMPTY)
        assertEquals(emptyList<String>(), effects)
        castShowsTheNewQueue(itemL)
        castServiceListener().onTracksChanged(Tracks.EMPTY)
        assertEquals(listOf("now:L", "continue:L"), effects)
    }

    @Test
    fun theEarlierQueueIsNotSavedToTheServer_andTheNewOneIs() {
        val (service, _) = afterACastSessionOnLAndM()
        App.getInstance().preferences.edit().putBoolean("queue_syncing", true).commit()
        secondCastSession(service)
        Mockito.mockConstruction(QueueRepository::class.java).use { repositories ->
            fun sent() = repositories.constructed().flatMap { Mockito.mockingDetails(it).invocations }
                .filter { it.method.name == "savePlayQueueToServer" }
                .map { it.arguments[0] as String to it.arguments[1] as Long }
            castPlaysTo(500_000) // the save of the change, then the periodic ones
            assertEquals(emptyList<Pair<String, Long>>(), sent())
            castShowsTheNewQueue(itemA) // no further report: the periodic save is still scheduled
            castPos = 44_000
            ShadowLooper.idleMainLooper(35, TimeUnit.SECONDS)
            assertEquals("A" to 44_000L, sent().lastOrNull())
        }
    }

    @Test
    fun theSameSongUnderANewWindowId_isSavedBeforeTheOldRemovalIsReported() {
        val (service, _) = afterAFirstCastSession()
        secondCastSession(service)
        castFirstId = 11 // the same [A, L], under new ids
        castPauses(210_000)
        assertEquals(210_000L, savesOf("L").last().ms)
    }

    @Test
    fun withNoHeldQueue_aCompletedSongIsStillDeletedCountedAndKeptInHistory_onThePhoneAndOnCast() {
        val (service, exo) = start()
        exo.setMediaItems(listOf(itemA, itemL), 1, 798_000); idle()
        fun assertCompletesL(expected: List<String>, report: () -> Unit) {
            effects.clear()
            val before = calls.size
            report(); idle()
            assertEquals(expected, effects)
            assertEquals(listOf<String?>("L"), calls.drop(before).filterIsInstance<Call.Complete>().map { it.id })
        }
        val played = listOf("play:L", "history:L")
        assertCompletesL(played) { serviceListenerOn(exo).onPlaybackStateChanged(Player.STATE_ENDED) }
        service.onCastSessionAvailable(); idle() // the Cast player showed nothing: nothing is held
        castQueue = listOf(itemA, itemL); castIndex = 1
        Mockito.`when`(castPlayers.constructed().last().mediaMetadata).thenReturn(itemL.mediaMetadata)
        assertCompletesL(played) { castServiceListener().onPlaybackStateChanged(Player.STATE_ENDED) }
        assertCompletesL(played + "lastPlayed:M") {
            castServiceListener().onPositionDiscontinuity(
                position(itemL, 1, 799_000), position(itemM, 2, 0), Player.DISCONTINUITY_REASON_AUTO_TRANSITION)
        }
    }

    // ---- 19. an earlier queue that comes back after the Cast player emptied itself

    /** [items] as a receiver gives them back once the Cast player has forgotten them: converted both ways. */
    private fun fromTheReceiver(items: List<MediaItem>) =
        CastMediaItemConverter().let { converter -> items.map { converter.toMediaItem(converter.toMediaQueueItem(it)) } }

    private class Resumed(val service: MediaService, val earlier: List<MediaItem>, val sentNow: List<MediaItem>)

    /**
     * The session of [afterACastSessionOnLAndM] comes back: the client is new and has no status, so the player empties
     * itself and reports a removal; then the receiver still answers with the queue [L, M] it was given before.
     */
    private fun resumedWithTheEarlierQueue(): Resumed {
        val (service, _) = afterACastSessionOnLAndM()
        val earlier = fromTheReceiver(castLoaded)
        secondCastSession(service)
        val sentNow = castLoaded
        castQueue = emptyList()
        castReports(position(itemL, 0, 0), position(itemL, 0, 0), Player.DISCONTINUITY_REASON_REMOVE)
        castQueue = earlier; castIndex = 0
        return Resumed(service, earlier, sentNow)
    }

    @Test
    fun anEarlierQueueShownAfterThePlayerEmptiedItself_keepsTheNewerPosition() {
        resumedWithTheEarlierQueue()
        val stored = storedOfL()
        val before = calls.size
        castPauses(500_000)
        castPlaysForAWhile(500_000) // the periodic save
        castReports(position(itemL, 0, 500_000), position(itemL, 0, 0), Player.DISCONTINUITY_REASON_REMOVE) // cleared again
        castPauses(500_000)
        assertEquals(before, calls.size)
        assertEquals(stored, storedOfL())
        assertEquals(emptyList<String>(), effects)
    }

    @Test
    fun theNewSongNamedWhileTheEarlierQueueShows_completesNothingFromIt() {
        val resumed = resumedWithTheEarlierQueue()
        val stored = storedOfL()
        val before = calls.size
        val left = position(resumed.earlier[0], 0, 500_000)
        castShowsTheNewQueue(*resumed.sentNow.toTypedArray())
        castReports(left, position(resumed.sentNow[0], 0, 0), Player.DISCONTINUITY_REASON_AUTO_TRANSITION)
        castServiceListener().onMediaItemTransition(resumed.sentNow[0], Player.MEDIA_ITEM_TRANSITION_REASON_AUTO); idle()
        assertEquals("no completion of L", before, calls.size)
        assertEquals(stored, storedOfL())
        assertEquals("only the new song", listOf("lastPlayed:A"), effects)
    }

    @Test
    fun oneEarlierSongRemovedWhileAnotherShows_savesNeither() {
        val resumed = resumedWithTheEarlierQueue()
        val saves = savesOf("M").size
        castQueue = resumed.earlier.drop(1); castFirstId = 2
        castReports(Player.PositionInfo(1, 0, resumed.earlier[0], null, 0, 500_000, 500_000, -1, -1),
            position(resumed.earlier[1], 0, 500_000), Player.DISCONTINUITY_REASON_REMOVE)
        castPauses(500_000)
        castPlaysForAWhile(500_000)
        drain()
        assertEquals("saves of M, finished on the phone", saves, savesOf("M").size)
        assertEquals(BookmarkDeletionOutbox.KIND, outboxRow("M")!!.kind)
    }

    @Test
    fun anOrdinarySkipPastTheThreshold_countsOnePlayAndOneHistoryEntry_onThePhone() {
        val (_, exo) = start()
        exo.setMediaItems(listOf(itemL, itemA), 0, 650_000); idle()
        effects.clear()
        exo.seekTo(1, 0); idle()
        assertEquals("$effects", 1, effects.count { it == "play:L" })
        assertEquals("$effects", 1, effects.count { it == "history:L" })
    }
}
