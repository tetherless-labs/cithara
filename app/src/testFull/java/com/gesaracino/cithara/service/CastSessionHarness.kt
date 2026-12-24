package com.gesaracino.cithara.service

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Bundle
import androidx.media3.cast.CastPlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.MimeTypes
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.test.core.app.ApplicationProvider
import com.gesaracino.cithara.App
import com.gesaracino.cithara.library.LibraryGraph
import com.gesaracino.cithara.library.bookmark.BookmarkDeletionOutbox
import com.gesaracino.cithara.library.bookmark.BookmarkPositionOutbox
import com.gesaracino.cithara.library.plays.PlayReportOutbox
import com.gesaracino.cithara.library.server.ActiveServer
import com.gesaracino.cithara.model.Queue
import com.gesaracino.cithara.model.Server
import com.gesaracino.cithara.testutil.network.OfflineModeState
import com.gesaracino.cithara.provider.AlbumArtContentProvider
import com.gesaracino.cithara.repository.ChronologyRepository
import com.gesaracino.cithara.repository.QueueRepository
import com.gesaracino.cithara.repository.ResumeBookmarkSync
import com.gesaracino.cithara.util.Preferences
import com.google.android.gms.cast.framework.CastContext
import com.google.android.gms.cast.framework.CastSession
import com.google.android.gms.cast.framework.SessionManager
import com.google.android.gms.cast.framework.SessionManagerListener
import com.google.android.gms.cast.framework.media.RemoteMediaClient
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability
import com.google.android.gms.tasks.TaskCompletionSource
import com.google.android.gms.tasks.Tasks
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.mockito.MockedStatic
import org.mockito.Mockito
import org.mockito.invocation.InvocationOnMock
import org.mockito.kotlin.any
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ServiceController
import org.robolectric.shadows.ShadowLooper
import org.robolectric.shadows.ShadowNetworkCapabilities
import java.util.concurrent.ExecutorService
import java.util.concurrent.TimeUnit

/**
 * The harness of the tests of a Cast session that comes back (no test of its own).
 *
 * The real Full [MediaService], Media3's real [CastPlayer] and Google's real `RemoteMediaClient` and `MediaQueue`.
 * Only the receiver's JSON answers are simulated, and they repeat what the app really sent (the items of its `LOAD`
 * and `QUEUE_INSERT` requests). No receiver and no device. The client is built through two obfuscated classes of
 * the Cast library; a new library version may need them renamed here.
 */
@UnstableApi
abstract class CastSessionHarness {
    protected lateinit var availability: MockedStatic<GoogleApiAvailability>
    protected lateinit var castContextStatic: MockedStatic<CastContext>
    protected lateinit var manager: MockedStatic<MediaManager>
    protected lateinit var activeServer: MockedStatic<ActiveServer>
    protected val controllers = mutableListOf<ServiceController<MediaService>>()
    protected val server = "srv"

    protected lateinit var service: MediaService
    protected lateinit var phone: ExoPlayer
    protected lateinit var cast: CastPlayer

    protected val saves = mutableListOf<Pair<String, Long>>()
    protected val completed = mutableListOf<String>()
    protected val effects = mutableListOf<String>() // "play:L", "history:L", "lastPlayed:M", ...
    protected var keepRecords = false // plays and history are then really saved, not only noted
    protected var keepQueueTimes = false // the queue rows' last-played time is then really written
    protected var runContinuousPlay = false // continuous play then runs, not only noted

    // With what the app's own items hold: the service records a play and its history from the extras.
    protected fun song(id: String, seconds: Int) = MediaItem.Builder().setMediaId(id)
        .setUri("https://example.invalid/$id.mp3").setMimeType(MimeTypes.BASE_TYPE_AUDIO)
        .setMediaMetadata(MediaMetadata.Builder().setTitle(id).setArtist("Artist $id").setAlbumTitle("Album $id")
            .setArtworkUri(AlbumArtContentProvider.contentUri("cover-$id"))
            .setExtras(Bundle().apply {
                putString("id", id); putString("type", "music"); putInt("duration", seconds)
                putString("title", id); putString("artist", "Artist $id"); putString("album", "Album $id")
                putString("albumId", "album-$id"); putString("coverArtId", "cover-$id")
            }).build()).build()

    protected val a = song("A", 200)
    protected val l = song("L", 800) // over 10 minutes: resumable, so it reaches the resume store
    protected val m = song("M", 900)

    @Before
    fun setUp() {
        // Media3 keeps the Cast context of the first test in a process-wide object.
        Class.forName("androidx.media3.cast.Cast").getDeclaredField("singletonInstance")
            .apply { isAccessible = true }.set(null, null)
        App.getInstance().preferences.edit().clear().commit()
        // What the app sends a receiver is checked against the account in use; the address resolves to nothing.
        signIn("https://example.invalid", "user")
        val context = ApplicationProvider.getApplicationContext<Context>()
        val connectivity = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val capabilities = ShadowNetworkCapabilities.newInstance()
        shadowOf(capabilities).addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        shadowOf(capabilities).addCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        shadowOf(capabilities).addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
        shadowOf(connectivity).setNetworkCapabilities(connectivity.activeNetwork, capabilities)
        // The active server is answered on the test thread only, so nothing is sent over the network.
        activeServer = Mockito.mockStatic(ActiveServer::class.java)
        activeServer.`when`<String?> { ActiveServer.current() }.thenReturn(server)
        emptyDatabase()
        io {
            LibraryGraph.database.serverDao().insertNew(Server(server, server, "user", "secret", "https://example.invalid", 0, false, null))
            LibraryGraph.database.queueDao().insertAll(listOf("A", "L", "M").mapIndexed { i, id -> Queue(id, i, 0, 0, null, server) })
        }
        val api = mock<GoogleApiAvailability> { on { isGooglePlayServicesAvailable(any()) } doReturn ConnectionResult.SUCCESS }
        availability = Mockito.mockStatic(GoogleApiAvailability::class.java)
        availability.`when`<GoogleApiAvailability> { GoogleApiAvailability.getInstance() }.thenReturn(api)
        castContextStatic = Mockito.mockStatic(CastContext::class.java)
        castContextStatic.`when`<Any> { CastContext.getSharedInstance(any(), any()) }
            .thenAnswer { TaskCompletionSource<CastContext>().also { castContextTask = it }.task }
        // A spy: positions and completions are recorded and then run for real; what needs a network is only recorded.
        // Plays and history run for real too in the tests that read what is stored.
        manager = Mockito.mockStatic(MediaManager::class.java) { call: InvocationOnMock ->
            val item = call.arguments.firstOrNull() as? MediaItem
            when (call.method.name) {
                "setResumePoint" -> { item?.let { saves += it.mediaId to call.arguments[1] as Long }; call.callRealMethod() }
                "deleteResumePoint" -> { item?.let { completed += it.mediaId }; call.callRealMethod() }
                // The overload with a sender is the inside of the other one.
                "scrobble" -> if (call.method.parameterCount != 2) call.callRealMethod() else {
                    val play = call.arguments[1] as Boolean
                    effect(if (play) "play" else "now", item)
                    if (play && keepRecords) call.callRealMethod() else null
                }
                "saveChronology" -> {
                    effect("history", item)
                    if (keepRecords) {
                        // A history row takes its server from this preference. Set for this call alone, so that
                        // nothing on another thread finds a server to send to.
                        Preferences.setServerId(ActiveServer.current())
                        try { call.callRealMethod() } finally { Preferences.setServerId(null) }
                    } else null
                }
                "setLastPlayedTimestamp" -> { effect("lastPlayed", item); if (keepQueueTimes) call.callRealMethod() else null }
                "continuousPlay" -> { effect("continue", item); if (runContinuousPlay) call.callRealMethod() else null }
                else -> call.callRealMethod()
            }
        }
        startApp()
    }

    protected lateinit var castContextTask: TaskCompletionSource<CastContext>

    protected fun signIn(address: String, user: String) {
        Preferences.setServer(address)
        Preferences.setUser(user)
        App.getSubsonicClientInstance(true)
    }

    protected fun startApp() {
        val controller = Robolectric.buildService(MediaService::class.java).create().also { controllers += it }
        castContextTask.setResult(castContext)
        idle()
        service = controller.get()
        phone = field(BaseMediaService::class.java, "exoplayer") as ExoPlayer
        cast = field(MediaService::class.java, "castPlayer") as CastPlayer
    }

    @After
    fun tearDown() {
        controllers.forEach { runCatching { it.destroy() } }
        runCatching { manager.close() }; runCatching { castContextStatic.close() }
        runCatching { availability.close() }; runCatching { activeServer.close() }
        val ended = runCatching { endWhatIsUnderWay() }
        App.getInstance().preferences.edit().clear().commit()
        App.getSubsonicClientInstance(true)
        // The address signed in to resolves to nothing, so the app can have recorded the server as unreachable, which
        // the process would keep: every later test would start in offline mode. Left as a new process has it.
        OfflineModeState().forgetServer()
        ended.getOrThrow()
    }

    /**
     * Empties the database behind the fence the app itself closes when it leaves a library. The tests use the same server
     * ids in one process: a send that is still under way, whose answer comes later, then writes nothing for the next one.
     */
    protected fun emptyDatabase() = io {
        val servers = (LibraryGraph.database.serverDao().allSync.map { it.serverId } + server).distinct()
        val fence = LibraryGraph.serverChangeCounter
        servers.forEach { fence.beginPurge(it) }
        try {
            LibraryGraph.database.clearAllTables()
        } finally {
            servers.forEach { fence.endPurge(it) }
        }
    }

    /** Nothing this test has started for its queue goes on in the next one: the writes, the timer of the edits, the send. */
    private fun endWhatIsUnderWay() {
        localWritesDone()
        val timer = LibraryGraph::class.java.getDeclaredField("queueEditSend").apply { isAccessible = true }.get(LibraryGraph) as Job?
        io { timer?.cancelAndJoin() }
        emptyDatabase()
        // One pass runs at a time: this one has nothing to send, and returns once a pass still under way has ended.
        io { withTimeout(20_000) { LibraryGraph.outboxProcessor.run(server) } }
    }

    /** The writes asked for so far, of the queue and of the positions, have run. */
    private fun localWritesDone() {
        for ((owner, name) in listOf(MediaManager::class.java to "backgroundExecutor", QueueRepository::class.java to "dbExecutor")) {
            val executor = owner.getDeclaredField(name).apply { isAccessible = true }.get(null) as ExecutorService
            executor.submit {}.get(20, TimeUnit.SECONDS)
        }
        drain()
    }

    /** Returns when every change made so far is written and the app counts none as unsent, however long the server takes. */
    protected fun awaitEverythingSent(of: String = server) {
        // Twice: what the background prepares is written only after the main thread had its turn.
        repeat(2) { idle(); localWritesDone() }
        val sent = io { withTimeoutOrNull(20_000) { LibraryGraph.database.pendingChangesDao().observeCount(of).first { it == 0 } } }
        assertTrue("never sent: ${outbox(of).map { "${it.kind} ${it.state}" }}", sent != null)
    }

    protected fun effect(what: String, item: MediaItem?): Any? {
        item?.let { effects += "$what:${it.mediaId}" }
        return null
    }

    protected fun field(owner: Class<*>, name: String): Any =
        owner.getDeclaredField(name).apply { isAccessible = true }.get(service)!!

    protected fun idle() = ShadowLooper.idleMainLooper()

    protected fun pass(seconds: Long) = ShadowLooper.idleMainLooper(seconds, TimeUnit.SECONDS)

    protected fun <T> io(body: suspend () -> T): T = runBlocking(Dispatchers.IO) { body() }

    /** Everything queued in the real local order (saves, completions) has run. */
    protected fun drain() = io { withTimeout(20_000) { ResumeBookmarkSync.local.enqueue(server) {}.join() } }

    protected fun bookmarkOfL(): String? {
        drain()
        return io { LibraryGraph.database.outboxDao().forServer(server).singleOrNull { it.operationId == LibraryGraph.bookmarkDeletion.key("L") } }?.kind
    }

    protected fun storedL(): Long? = Preferences.resumePointForBookmark(server, "L", "L")?.position

    /** The service's listener on the phone player, to report what a player with no real audio cannot. */
    protected fun phoneReports(): Player.Listener {
        val listeners = generateSequence<Class<*>>(phone.javaClass) { it.superclass }
            .firstNotNullOf { type -> type.declaredFields.firstOrNull { it.name == "listeners" } }
            .apply { isAccessible = true }.get(phone)
        val holders = listeners.javaClass.getDeclaredField("listeners").apply { isAccessible = true }.get(listeners) as Iterable<*>
        return holders.map { h -> h!!.javaClass.getDeclaredField("listener").apply { isAccessible = true }.get(h) as Player.Listener }
            .last { it.javaClass.name.contains("BaseMediaService") }
    }

    // ---- the Cast session and the receiver

    protected val sessionListeners = mutableListOf<SessionManagerListener<CastSession>>()

    protected val castContext: CastContext by lazy {
        val sessions = mock<SessionManager>()
        Mockito.doAnswer { @Suppress("UNCHECKED_CAST") sessionListeners.add(it.arguments[0] as SessionManagerListener<CastSession>); null }
            .`when`(sessions).addSessionManagerListener(any<SessionManagerListener<CastSession>>(), any())
        mock<CastContext> { on { sessionManager } doReturn sessions }
    }

    protected val sent = mutableListOf<JSONObject>() // every request the app sent to the receiver

    protected class Link(val session: CastSession, val client: RemoteMediaClient)

    /** What a Cast session does at every connection: a new client with no status, which asks for one. */
    protected fun connect(): Link {
        val done = Tasks.forResult<Void>(null)
        val channel = mock<com.google.android.gms.cast.zzq>()
        Mockito.`when`(channel.zza()).thenReturn(true)
        Mockito.`when`(channel.zzf(any(), any())).thenAnswer { sent += JSONObject(it.arguments[1] as String); done }
        Mockito.`when`(channel.zzq(any(), any())).thenReturn(done)
        Mockito.`when`(channel.zzr(any())).thenReturn(done)
        val client = RemoteMediaClient(com.google.android.gms.cast.internal.zzar(null))
        client.zza(channel); client.zzb()
        val session = mock<CastSession>()
        Mockito.`when`(session.remoteMediaClient).thenReturn(client)
        return Link(session, client)
    }

    protected fun startSession(): Link = connect().also { sessionListeners.last().onSessionStarted(it.session, "s"); idle() }

    protected fun resume(): Link = connect().also { sessionListeners.last().onSessionResumed(it.session, false); idle() }

    protected fun Link.lose() { sessionListeners.last().onSessionSuspended(session, 1); client.zza(null); idle() }

    protected fun Link.end() { sessionListeners.last().onSessionEnded(session, 0); client.zza(null); idle() }

    protected fun Link.say(message: JSONObject) { client.onMessageReceived(mock(), "urn:x-cast:com.google.cast.media", message.toString()); idle() }

    protected fun request(type: String) = sent.last { it.getString("type") == type }

    /** The items the app last sent, exactly as it sent them. */
    protected fun loadedItems(): JSONArray = request("LOAD").getJSONObject("queueData").getJSONArray("items")

    /** The receiver's answer: it plays [items], numbered from [firstId], at [index] and [seconds]. */
    protected fun Link.status(items: JSONArray, firstId: Int, index: Int, seconds: Int, mediaSession: Int, requestId: Int = 0,
        ids: List<Int> = List(items.length()) { firstId + it }, state: String = "PLAYING") {
        val queue = JSONArray()
        for (i in 0 until items.length()) queue.put(JSONObject(items.getJSONObject(i).toString()).put("itemId", ids[i]))
        val status = JSONObject().put("mediaSessionId", mediaSession).put("playerState", state).put("playbackRate", 1)
            .put("currentTime", seconds).put("supportedMediaCommands", 274447)
            .put("volume", JSONObject().put("level", 1).put("muted", false)).put("repeatMode", "REPEAT_OFF")
            .put("currentItemId", ids[index]).put("media", queue.getJSONObject(index).getJSONObject("media")).put("items", queue)
        say(JSONObject().put("type", "MEDIA_STATUS").put("requestId", requestId).put("status", JSONArray().put(status)))
    }

    /** The receiver's answer to the client's question for the ids of its queue. */
    protected fun Link.queueIds(firstId: Int, count: Int) = queueIdsOf(*IntArray(count) { firstId + it })

    protected fun Link.queueIdsOf(vararg ids: Int) {
        ShadowLooper.idleMainLooper(200, TimeUnit.MILLISECONDS)
        val answer = JSONArray()
        ids.forEach { answer.put(it) }
        say(JSONObject().put("type", "QUEUE_ITEM_IDS").put("requestId", request("QUEUE_GET_ITEM_IDS").getInt("requestId"))
            .put("itemIds", answer).put("sequenceNumber", 1))
    }

    /** The receiver shows [items]: its status, then its queue ids. */
    protected fun Link.shows(items: JSONArray, firstId: Int, index: Int, seconds: Int, mediaSession: Int, answering: String) {
        status(items, firstId, index, seconds, mediaSession, request(answering).getInt("requestId"))
        queueIds(firstId, items.length())
    }

    /**
     * The receiver plays [items] at [index] and describes only the entries at [described]: a real `MediaQueue` holds a
     * part of its queue, and which part is not documented. Its ids number the whole queue from [firstId].
     * [idsFirst]: the ids of the queue arrive before the description of those entries.
     */
    protected fun Link.describes(items: JSONArray, index: Int, seconds: Int, described: IntRange = index - 1..index + 1,
        firstId: Int = 1, mediaSession: Int = 1, idsFirst: Boolean = false) {
        val near = described.filter { it in 0 until items.length() }
        val some = JSONArray()
        near.forEach { some.put(items.getJSONObject(it)) }
        val ids = near.map { firstId + it }
        val answering = request("GET_STATUS").getInt("requestId")
        if (idsFirst) {
            // A status that names the current entry only, then the ids, then the status with the description.
            val current = near.indexOf(index)
            status(JSONArray().put(some.getJSONObject(current)), firstId, 0, seconds, mediaSession, answering, listOf(ids[current]))
            queueIds(firstId, items.length())
        }
        status(some, firstId, near.indexOf(index), seconds, mediaSession, if (idsFirst) 0 else answering, ids)
        if (!idsFirst) queueIds(firstId, items.length())
    }

    // ---- the story

    protected lateinit var firstItems: JSONArray

    /** [A, L, M] is cast at L, 120 s; the receiver shows it for a while. Ids 1 to 3. */
    protected fun firstSession(): Link {
        phone.setMediaItems(listOf(a, l, m), 1, 27_942); phone.playWhenReady = true; idle()
        val one = startSession()
        firstItems = loadedItems()
        one.shows(firstItems, 1, 1, 120, 1, "LOAD")
        assertEquals("L", cast.currentMediaItem?.mediaId)
        pass(40)
        return one
    }

    /** The phone goes on alone: L to 600 s, then [next] from its start; L is completed there when [finishL]. */
    protected fun phoneGoesOn(finishL: Boolean, next: List<MediaItem> = listOf(a, l, m), at: Int = next.indexOf(m)) {
        phone.seekTo(600_000); idle()
        phoneReports().onIsPlayingChanged(false)
        drain()
        assertEquals(600_000L, storedL())
        phone.setMediaItems(next, at, 1_000); phone.playWhenReady = true; idle()
        if (finishL) phoneReports().onPositionDiscontinuity(
            Player.PositionInfo("x", 1, l, null, 1, 799_000, 799_000, -1, -1),
            Player.PositionInfo("y", 2, m, null, 2, 0, 0, -1, -1), Player.DISCONTINUITY_REASON_AUTO_TRANSITION)
        idle()
        assertEquals(if (finishL) BookmarkDeletionOutbox.KIND else BookmarkPositionOutbox.KIND, bookmarkOfL())
        forget()
    }

    protected fun forget() { saves.clear(); completed.clear(); effects.clear(); sent.clear() }

    protected fun Link.showsTheQueueJustSent(firstId: Int = 4) =
        shows(loadedItems(), firstId, loadedItems().length() - 1, 1, 9, "LOAD")

    protected fun savesOfL() = saves.filter { it.first == "L" }.map { it.second }

    protected fun assertLStaysDeleted() {
        assertEquals("saves of L after its completion", emptyList<Long>(), savesOfL())
        assertEquals(emptyList<String>(), completed)
        assertEquals(BookmarkDeletionOutbox.KIND, bookmarkOfL())
    }

    // ---- the receiver answers with its earlier queue before the new one

    protected fun theEarlierQueueFirst(forSeconds: Long) {
        firstSession().lose()
        phoneGoesOn(finishL = true)
        val two = resume()
        two.shows(firstItems, 1, 1, 500, 1, "GET_STATUS")
        assertEquals("the earlier queue is shown again", "L", cast.currentMediaItem?.mediaId)
        pass(forSeconds)
        assertEquals("nothing about the earlier queue", emptyList<String>(), effects)
        two.showsTheQueueJustSent()
        pass(1)
        assertEquals("M", cast.currentMediaItem?.mediaId)
        assertLStaysDeleted()
    }

    // ---- what is stored, for items the app gets back from the receiver alone

    protected fun stored(id: String): Long? = Preferences.resumePointForBookmark(server, id, id)?.position

    protected fun outbox(of: String = server) = io { LibraryGraph.database.outboxDao().forServer(of) }

    protected fun savedPlays(of: String = server): List<String> =
        outbox(of).filter { it.kind == PlayReportOutbox.KIND }.map { JSONObject(it.payload).getString("songId") }.sorted()

    protected fun historyRows(of: String = server): List<String> {
        // History is saved on one thread, in call order.
        (ChronologyRepository::class.java.getDeclaredField("SAVE_EXECUTOR").apply { isAccessible = true }.get(null)
            as ExecutorService).submit {}.get(20, TimeUnit.SECONDS)
        return io { LibraryGraph.database.chronologyDao().getLastPlayedSync(of, 100) }
            .map { "${it.id}|${it.title}|${it.artist}|${it.album}|${it.albumId}|${it.coverArtId}|${it.duration}" }.sorted()
    }

    protected fun historyPlays(): List<String> =
        LibraryGraph.database.openHelper.readableDatabase.query("SELECT song_id FROM chronology_play ORDER BY song_id")
            .use { rows -> generateSequence { if (rows.moveToNext()) rows.getString(0) else null }.toList() }

    protected val seconds = mapOf("L" to 800, "M" to 900)

    protected fun row(id: String) = "$id|$id|Artist $id|Album $id|album-$id|cover-$id|${seconds[id]}"

    /** The row of a song first heard from an item the receiver gave back: it repeats no artist and no album. */
    protected fun bareRow(id: String) = "$id|$id|null|null|null|cover-$id|${seconds[id]}"

    /**
     * One saved play report and one history play for each listening, and one history row for each song; [bare] are
     * the songs whose row has no artist and album.
     */
    protected fun assertPlayed(vararg ids: String, bare: Set<String> = emptySet()) {
        assertEquals("plays counted", ids.toList(), effects.filter { it.startsWith("play:") }.map { it.removePrefix("play:") })
        val history = historyRows()
        // A play report is saved off the main thread.
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (savedPlays().size < ids.size && System.nanoTime() < deadline) Thread.sleep(10)
        assertEquals("saved play reports", ids.sorted(), savedPlays())
        assertEquals("history plays", ids.sorted(), historyPlays())
        assertEquals("history rows", ids.distinct().sorted().map { if (it in bare) bareRow(it) else row(it) }, history)
    }

    /** Completed: the deletion waits to be sent, and Continue listening shows no position of L. */
    protected fun assertBookmarkOfLDeleted() {
        assertEquals(BookmarkDeletionOutbox.KIND, bookmarkOfL()) // also waits for the saves queued before
        val shown = io {
            LibraryGraph.bookmarkDeletion.visiblePoints(server, listOfNotNull(Preferences.resumePointForBookmark(server, "L", "L")))
        }
        assertEquals(emptyList<Long>(), shown.map { it.position })
    }

    protected fun assertBookmarkOfL(atLeast: Long) {
        assertEquals(BookmarkPositionOutbox.KIND, bookmarkOfL()) // also waits for the saves queued before
        assertTrue("stored position of L: ${stored("L")}", (stored("L") ?: -1) >= atLeast)
    }

    protected fun phonePausesAt(ms: Long) {
        phone.seekTo(ms); idle()
        phoneReports().onIsPlayingChanged(false)
        drain()
    }

    protected fun restartApp() {
        controllers.last().destroy()
        drain()
        startApp()
        assertEquals(0, phone.mediaItemCount)
    }

    protected fun assertNothingIsStored(vararg servers: String) {
        drain()
        for (of in servers) {
            assertEquals("outbox of $of", emptyList<String>(), outbox(of).map { "${it.kind} ${it.operationId}" })
            for (id in listOf("L", "M")) assertNull(Preferences.resumePointForBookmark(of, id, id))
            assertEquals(emptyList<String>(), historyRows(of))
        }
        assertEquals(emptyList<String>(), historyPlays())
    }

    /** The receiver plays [items] to a phone that handed nothing over: each way the service would record them. */
    protected fun joinPlayAndReturn(items: JSONArray, last: String = "M") {
        keepRecords = true
        val two = resume()
        two.shows(items, 1, 1, 500, 1, "GET_STATUS")
        assertNull(cast.currentMediaItem?.mediaMetadata?.extras)
        pass(40)
        two.status(items, 1, 2, 0, 1)
        pass(40)
        two.status(items, 1, 2, 300, 1)
        two.end()
        assertEquals(last, phone.currentMediaItem?.mediaId)
        phonePausesAt(700_000)
        phone.seekToPreviousMediaItem(); idle()
    }

    // ---- what the account already has stays as it is, whatever an item that cannot be verified does

    /** L's position from the cast, a position of M and a history row of L, all of this server and account. */
    protected fun withStoredState(): Link {
        val one = firstSession()
        MediaManager.setResumePoint(m, 111_000)
        keepRecords = true
        MediaManager.saveChronology(l)
        assertBookmarkOfL(atLeast = 120_000)
        assertEquals(listOf(row("L")), historyRows())
        assertEquals(111_000L, stored("M"))
        forget()
        return one
    }

    /** Every outbox row, resume point, history row and play of both servers, and the queue rows of [rows]. */
    protected fun everythingStored(rows: List<String> = listOf("A", "L", "M")): String {
        drain()
        historyRows() // waits for the history saves
        return buildString {
            for (of in listOf(server, "other")) {
                appendLine("$of outbox ${outbox(of)}")
                appendLine("$of points ${listOf("A", "L", "M").map { Preferences.resumePointForBookmark(of, it, it) }}")
                val history = io { LibraryGraph.database.chronologyDao().getLastPlayedSync(of, 100) }
                appendLine("$of history ${history.map { "${it.id}|${it.artist}|${it.albumId}|${it.timestamp}" }}")
                val queue = io { LibraryGraph.database.queueDao().getAllSimple(of) }.filter { it.id in rows }
                appendLine("$of queue ${queue.map { "${it.id}|${it.lastPlay}|${it.playingChanged}" }}")
            }
            appendLine("plays ${historyPlays()}")
        }
    }

    /**
     * The app is closed, [change] happens, and the app joins a receiver that plays [items] to the end of the queue and
     * on the phone after: what was stored before is exactly what is stored after.
     */
    protected fun assertNothingChanges(items: () -> JSONArray = { firstItems }, last: String = "M", change: () -> Unit) {
        controllers.last().destroy()
        drain()
        change()
        startApp()
        forget()
        val before = everythingStored()
        joinPlayAndReturn(items(), last)
        assertEquals(before, everythingStored())
        assertEquals("$effects $saves $completed", 0, effects.size + saves.size + completed.size)
    }

    protected fun switchTo(other: String) {
        io { LibraryGraph.database.serverDao().insertNew(Server(other, other, "user", "secret", "https://example.invalid", 0, false, null)) }
        activeServer.`when`<String?> { ActiveServer.current() }.thenReturn(other)
    }

    protected fun altered(change: (JSONObject) -> Unit): JSONArray {
        val items = JSONArray(firstItems.toString())
        for (i in 0 until items.length()) change(items.getJSONObject(i).getJSONObject("media"))
        return items
    }

    protected fun description(media: JSONObject) = media.getJSONObject("customData").getJSONObject("cithara")

    /** As an earlier version sent them: named with no custom entry, and before that the media id alone. */
    protected fun olderItems(named: Boolean) = altered { media ->
        media.getJSONObject("customData").remove("cithara")
        if (!named) media.put("contentId", media.getString("contentId").substringAfter("/"))
    }
}
