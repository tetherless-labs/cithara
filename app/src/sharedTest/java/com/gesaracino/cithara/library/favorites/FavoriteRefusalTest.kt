package com.gesaracino.cithara.library.favorites

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.gesaracino.cithara.core.coroutines.DispatcherProvider
import com.gesaracino.cithara.core.network.ProbeProfile
import com.gesaracino.cithara.core.network.ServerProber
import com.gesaracino.cithara.core.network.ServerReachability
import com.gesaracino.cithara.core.network.SignInSignals
import com.gesaracino.cithara.library.outbox.WriteResult
import com.gesaracino.cithara.database.AppDatabase
import com.gesaracino.cithara.database.TestDatabases
import com.gesaracino.cithara.database.cancelAndJoinBlocking
import com.gesaracino.cithara.database.userstate.RatingConfirmationVersion
import com.gesaracino.cithara.interfaces.StarCallback
import com.gesaracino.cithara.library.album.toSongEntity
import com.gesaracino.cithara.library.outbox.OutboxAuthResume
import com.gesaracino.cithara.library.outbox.PendingChangeKind
import com.gesaracino.cithara.library.outbox.PendingChangeState
import com.gesaracino.cithara.library.outbox.UnsentChangesList
import com.gesaracino.cithara.library.starred.StoredStar
import com.gesaracino.cithara.library.starred.keptStars
import com.gesaracino.cithara.library.sync.ServerChangeCounter
import com.gesaracino.cithara.library.sync.SyncCoordinator
import com.gesaracino.cithara.model.Favorite
import com.gesaracino.cithara.model.Server
import com.gesaracino.cithara.subsonic.models.Child
import com.gesaracino.cithara.subsonic.protocol.ApiOutcome
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.onSubscription
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.Date
import java.util.concurrent.CopyOnWriteArrayList
import java.util.function.Consumer

/**
 * A like the server DEFINITIVELY refused is kept (`favorite.refusal_code`, v37), never resent by itself,
 * shown as "Not accepted" with Discard and Try again, and the displayed favourite state returns to the last confirmed
 * one. Real database, real writer and processor; only the server's answer is scripted.
 */
@RunWith(AndroidJUnit4::class)
@OptIn(markerClass = [UnstableApi::class])
class FavoriteRefusalTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val dispatchers = object : DispatcherProvider {
        override val main = Dispatchers.IO
        override val default = Dispatchers.IO
        override val io = Dispatchers.IO
    }
    private val unusedSender = object : FavoriteSender {
        override fun star(id: String?, albumId: String?, artistId: String?, starCallback: StarCallback) = error("legacy sender used")
        override fun unstar(id: String?, albumId: String?, artistId: String?, starCallback: StarCallback) = error("legacy sender used")
    }
    private lateinit var db: AppDatabase
    private lateinit var scope: CoroutineScope
    /** The processors' own scope: the writer's loop in [scope] never ends, so a test that waits for triggers joins this one. */
    private lateinit var processorScope: CoroutineScope
    private lateinit var changes: ServerChangeCounter
    private lateinit var writer: FavoriteIntentWriter

    /** Every request the processors sent: the row's timestamp. */
    private val sent = CopyOnWriteArrayList<Long>()
    @Volatile private var answer: (Favorite) -> ApiOutcome = { ApiOutcome.Ok }
    @Volatile private var gate: CompletableDeferred<Unit>? = null
    @Volatile private var clock = 0L

    @Before fun setUp() {
        db = TestDatabases.inMemory(context)
        scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        processorScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        changes = ServerChangeCounter(scope)
        writer = FavoriteIntentWriter(db, changes, {}, scope, dispatchers, activeServer = { "a" })
        runBlocking {
            for (id in listOf("a", "b")) db.serverDao().insertNew(Server(id, id, "user", "secret", "https://example.test", 0, false, null))
            db.librarySongDao().upsertSongs(listOf("s", "t", "u").map { Child(it).apply { title = it }.toSongEntity("a", null, 1) })
        }
    }

    @After fun tearDown() { processorScope.cancelAndJoinBlocking(); scope.cancelAndJoinBlocking(); db.close() }

    /** A processor over the same database: a new one is "the app after a restart" (its in-memory budgets are empty). */
    private fun processor(
        coordinator: SyncCoordinator = SyncCoordinator(processorScope),
        active: String = "a",
    ) = FavoriteOutboxProcessor(db.favoriteDao(), unusedSender, coordinator, {},
        activeServerId = MutableStateFlow(active), scope = processorScope, dispatchers = dispatchers, nowMillis = { clock },
        serverSend = { _, row, _ ->
            sent += row.timestamp
            gate?.takeIf { sent.size == 1 }?.await()
            answer(row)
        }, changes = changes, refuse = writer::refuse)

    private suspend fun like(song: String, star: Boolean): Favorite {
        val saved = CompletableDeferred<Boolean>()
        writer.enqueue("a", changes.current("a"), song, null, null, star, null, Consumer { saved.complete(it.saved) })
        assertTrue(withTimeout(10_000) { saved.await() })
        return db.favoriteDao().getForServer("a").filter { it.songId == song }.maxBy { it.timestamp }
    }

    private suspend fun starred(song: String, server: String = "a") = db.librarySongDao().getSong(server, song)?.starred
    private suspend fun rows(song: String? = null) = db.favoriteDao().getForServer("a").filter { song == null || it.songId == song }
    private suspend fun settle() = withTimeout(30_000) { processorScope.coroutineContext.job.children.toList().joinAll() }

    @Test fun aDefinitiveRefusalIsKeptRevertedAndNeverRetriedAcrossARestartAndAReconnect() = runBlocking {
        val row = like("s", true)
        assertEquals(row.timestamp, starred("s"))
        answer = { ApiOutcome.NotAuthorized }
        val p = processor()
        p.flush()

        assertEquals(listOf(row.timestamp), sent.toList())
        assertEquals("SUBSONIC_50", rows("s").single().refusalCode)
        assertNull("the favourite returns to the last confirmed state", starred("s"))

        // More triggers in the same process, a counted reconnect, and "the app restarted": nothing is sent again.
        p.flush(); p.flush()
        p.onReconnect(); settle()
        p.onGatewayCleared(); settle()
        val restarted = processor()
        restarted.flush()
        restarted.onReconnect(); settle()
        assertEquals(1, sent.size)
        assertEquals("SUBSONIC_50", rows("s").single().refusalCode)
        assertNull(starred("s"))
    }

    @Test fun aRefusedUnlikeShowsTheItemStarredAgain() = runBlocking {
        db.librarySongDao().setStarred("a", "s", 5L)
        like("s", false)
        assertNull(starred("s"))
        answer = { ApiOutcome.NotAuthorized }
        processor().flush()
        assertEquals("SUBSONIC_50", rows("s").single().refusalCode)
        assertNotNull("the unlike was not accepted: the server still stars it", starred("s"))
    }

    @Test fun everyConclusiveRefusalIsKeptWithItsOwnCodeAndTheOthersAreNot() = runBlocking {
        val definitive = mapOf<ApiOutcome, String>(
            ApiOutcome.NotAuthorized to "SUBSONIC_50", ApiOutcome.MissingParameter to "SUBSONIC_10",
            ApiOutcome.VersionMismatch(20) to "SUBSONIC_20", ApiOutcome.VersionMismatch(30) to "SUBSONIC_30",
            // The same refusals as every other kind of change: a 43, an HTTP 403 and the other conclusive 4xx.
            ApiOutcome.AuthConflict(43) to "SUBSONIC_43", ApiOutcome.Http(403) to "HTTP_403", ApiOutcome.Http(400) to "HTTP_400",
            ApiOutcome.Http(413) to "HTTP_413",
            // The trial is over: the server's own conclusive answer, like every other kind of change.
            ApiOutcome.ServerError(60, null) to "SUBSONIC_60",
        )
        for ((outcome, code) in definitive) {
            db.favoriteDao().deleteAll()
            like("s", true)
            answer = { outcome }
            processor().flush()
            assertEquals("$outcome", code, rows("s").single().refusalCode)
        }
        val notDefinitive = listOf<ApiOutcome>(
            ApiOutcome.Network(java.io.IOException()), ApiOutcome.CacheOnly, ApiOutcome.Malformed,
            ApiOutcome.ServerError(0, null), ApiOutcome.ServerError(7, "x"),
            // A missing route and a request the server did not handle say nothing final about the like.
            ApiOutcome.Http(404), ApiOutcome.Http(410), ApiOutcome.Http(421), ApiOutcome.Http(425),
            ApiOutcome.Http(408), ApiOutcome.Http(429), ApiOutcome.Http(500), ApiOutcome.Http(503),
            ApiOutcome.WrongCredentials, ApiOutcome.MethodRefused(41), ApiOutcome.MethodRefused(42), ApiOutcome.AuthConflict(44),
        )
        for (outcome in notDefinitive) {
            db.favoriteDao().deleteAll()
            db.librarySongDao().setStarred("a", "s", null)
            val row = like("s", true)
            answer = { outcome }
            processor().flush()
            val kept = rows("s").single()
            assertNull("$outcome must not be a refusal", kept.refusalCode)
            assertEquals("$outcome keeps the like shown", row.timestamp, starred("s"))
        }
        // The item is gone (70): the row is removed, as before.
        db.favoriteDao().deleteAll()
        like("s", true)
        answer = { ApiOutcome.NotFound }
        processor().flush()
        assertTrue(rows("s").isEmpty())
    }

    @Test fun aRefusedLikeIsListedAsNotAcceptedWithTryAgainAndAnAcceptedOneIsNot() = runBlocking {
        like("s", true); like("t", true)
        answer = { if (it.songId == "s") ApiOutcome.NotAuthorized else ApiOutcome.Network(java.io.IOException()) }
        processor().flush()
        val list = UnsentChangesList({ db }).list("a").filter { it.kind == PendingChangeKind.LIKE }
        assertEquals(2, list.size)
        val refused = list.single { it.state == PendingChangeState.REFUSED }
        assertTrue(refused.canRetry)
        val waiting = list.single { it.state == PendingChangeState.WAITING }
        assertFalse(waiting.canRetry)
        assertEquals("the count is the list", 2, db.pendingChangesDao().observeCount("a").first())
    }

    @Test fun discardRemovesARefusedLikeAndKeepsTheConfirmedState() = runBlocking {
        like("s", true)
        answer = { ApiOutcome.NotAuthorized }
        processor().flush()
        assertTrue(writer.discard("a", changes.current("a"), "song:s"))
        assertTrue(rows("s").isEmpty())
        assertNull(starred("s"))
        assertTrue(UnsentChangesList({ db }).list("a").isEmpty())
        assertFalse("nothing is left to discard", writer.discard("a", changes.current("a"), "song:s"))
    }

    @Test fun tryAgainSendsTheRefusedLikeOnceMoreAndShowsItAgain() = runBlocking {
        val row = like("s", true)
        answer = { ApiOutcome.NotAuthorized }
        processor().flush()
        assertNull(starred("s"))
        assertFalse("a row that is not refused is not retried", writer.retry("a", changes.current("a"), "song:t"))

        answer = { ApiOutcome.Ok }
        assertTrue(writer.retry("a", changes.current("a"), "song:s"))
        assertNull(rows("s").single().refusalCode)
        assertEquals("shown again while it is sent", row.timestamp, starred("s"))
        processor().flush()
        assertEquals(listOf(row.timestamp, row.timestamp), sent.toList())
        assertTrue(rows("s").isEmpty())
        assertEquals(row.timestamp, starred("s"))
    }

    @Test fun aNewerLikeOrUnlikeOfTheItemSupersedesTheRefusedOne() = runBlocking {
        like("s", true)
        answer = { ApiOutcome.NotAuthorized }
        processor().flush()
        assertEquals("SUBSONIC_50", rows("s").single().refusalCode)

        answer = { ApiOutcome.Ok }
        val newer = like("s", true)
        assertEquals(newer.timestamp, starred("s"))
        processor().flush()
        assertEquals("the newer like is sent", newer.timestamp, sent.last())
        assertTrue("the refused row is superseded and gone", rows("s").isEmpty())
        assertEquals(newer.timestamp, starred("s"))
    }

    @Test fun aLateRefusalNeverOverwritesANewerMutation() = runBlocking {
        val older = like("s", true)
        val newer = like("s", false)
        assertNull(starred("s"))
        // Applied by hand, as a refusal of the first request that arrives after the second like was saved.
        assertFalse(writer.refuse("a", changes.current("a"), older, "SUBSONIC_50"))
        assertEquals(listOf(null, null), rows("s").map { it.refusalCode })
        assertNull(starred("s"))
        // A refusal of a row that is gone changes nothing either.
        db.favoriteDao().deleteAll()
        assertFalse(writer.refuse("a", changes.current("a"), newer, "SUBSONIC_50"))
        assertTrue(rows("s").isEmpty())
    }

    @Test fun aRefusalThatArrivesWhileANewerIntentWasSavedLeavesTheNewerOneToBeSent() = runBlocking {
        gate = CompletableDeferred()
        val first = like("s", true)
        val pass = processorScope.launch { processor().flush() }
        withTimeout(10_000) { while (sent.isEmpty()) delay(5) }
        val newer = like("s", false)
        answer = { if (it.timestamp == first.timestamp) ApiOutcome.NotAuthorized else ApiOutcome.Ok }
        gate!!.complete(Unit)
        withTimeout(30_000) { pass.join() }; settle()
        withTimeout(10_000) { while (rows("s").isNotEmpty()) delay(5) }
        assertEquals(listOf(first.timestamp, newer.timestamp), sent.toList())
        assertNull("the unlike the person made last is what shows", starred("s"))
    }

    @Test fun aRefusalOnOneServerNeverTouchesTheSameItemOnAnother() = runBlocking {
        val a = like("s", true)
        db.librarySongDao().upsertSongs(listOf(Child("s").apply { title = "s" }.toSongEntity("b", null, 1)))
        db.librarySongDao().setStarred("b", "s", 77L)
        db.favoriteDao().insert(Favorite(a.timestamp + 100, "s", null, null, false, "b"))
        answer = { ApiOutcome.NotAuthorized }
        processor().flush()
        assertEquals("SUBSONIC_50", rows("s").single().refusalCode)
        val other = db.favoriteDao().getForServer("b").single()
        assertNull(other.refusalCode)
        assertTrue(other.timestamp > a.timestamp)
        assertEquals(77L, starred("s", "b"))
        assertEquals(1, sent.size)
    }

    @Test fun anAuthenticationAnswerPausesTheLikeRaisesTheSignInSignalAndResumesWhenItClears() = runBlocking {
        val reachability = ServerReachability(MutableStateFlow("a"), scope, ServerProber { _: ProbeProfile -> })
        val signals = SignInSignals({ "a" }, { reachability })
        val coordinator = SyncCoordinator(processorScope, onOutcome = signals::onSyncOutcome)
        val row = like("s", true)
        answer = { ApiOutcome.WrongCredentials }
        val p = processor(coordinator)
        repeat(12) { p.flush() }
        assertTrue("the sign-in signal is raised", reachability.condition.value.signInNeeded)
        assertNull("no refusal", rows("s").single().refusalCode)
        assertEquals("no attempt budget is spent: every trigger asks again", 12, sent.size)
        assertEquals(row.timestamp, starred("s"))

        // The flag clears (a sign-in): the paused like is sent without anything else.
        answer = { ApiOutcome.Ok }
        // The clearing is announced to those listening only: sign in once the resume listens.
        val listening = CompletableDeferred<Unit>()
        val cleared = reachability.signInCleared.onSubscription { listening.complete(Unit) }
        val resume = scope.launch { OutboxAuthResume(cleared, { "a" }, {}, { p.requestFlush() }).run() }
        withTimeout(10_000) { listening.await() }
        reachability.recordSignedIn()
        withTimeout(10_000) { while (rows("s").isNotEmpty()) delay(10) }
        resume.cancel()
        assertEquals(13, sent.size)
    }

    @Test fun aLikeAnswered43OrABare403IsRefusedAndNeverRaisesTheSignInSignal() = runBlocking {
        for ((result, code) in listOf(WriteResult.Refused("r", "SUBSONIC_43") to "SUBSONIC_43", WriteResult.Refused("r", "HTTP_403") to "HTTP_403")) {
            db.favoriteDao().deleteAll()
            val reachability = ServerReachability(MutableStateFlow("a"), scope, ServerProber { _: ProbeProfile -> })
            val signals = SignInSignals({ "a" }, { reachability })
            val coordinator = SyncCoordinator(processorScope, onOutcome = signals::onSyncOutcome)
            like("s", true)
            answer = { FavoriteWriteSender.outcomeOf(result) }
            processor(coordinator).flush()
            assertEquals(code, rows("s").single().refusalCode)
            assertFalse("$code must not ask for a sign-in", reachability.condition.value.signInNeeded)
        }
    }

    @Test fun aStalledServerIsRetriedBoundedlyAndNeverBecomesARefusal() = runBlocking {
        val row = like("s", true)
        answer = { ApiOutcome.Network(java.io.IOException("read timeout")) }
        var p = processor()
        // 40 triggers, each later than the longest delay: at most the transient budget of 8 requests reaches the server.
        repeat(40) { p.flush(); clock += 20 * 60_000L }
        assertEquals(8, sent.size)
        assertTrue("always the same row: a star sets a value, a repeat has no other effect", sent.all { it == row.timestamp })
        // Triggers inside the delay of a failed row send nothing.
        p = processor()
        val before = sent.size
        p.flush(); p.flush(); p.flush()
        assertEquals(before + 1, sent.size)
        // A counted reconnect (and a restart) starts the budget again, by design: still bounded by 8 per start.
        p.onReconnect(); settle()
        assertEquals(before + 2, sent.size)
        assertNull("running out of attempts is never a refusal", rows("s").single().refusalCode)
        assertEquals(row.timestamp, starred("s"))
    }

    @Test fun theOverlaysThatReapplyQueuedLikesSkipRefusedRows() = runBlocking {
        db.favoriteDao().insert(Favorite(1, "s", null, null, true, "a", "SUBSONIC_50"))
        db.favoriteDao().insert(Favorite(2, "t", null, null, true, "a"))
        db.favoriteDao().insert(Favorite(3, null, "al1", null, true, "a", "SUBSONIC_50"))
        db.favoriteDao().insert(Favorite(4, null, "al2", null, true, "a"))
        db.favoriteDao().insert(Favorite(5, null, null, "ar1", true, "a", "SUBSONIC_50"))
        assertEquals(listOf("t", "al2"), db.favoriteDao().getPendingForServer("a").map { it.songId ?: it.albumId })
        assertEquals(listOf("t"), db.librarySongDao().observePendingFavorites("a").first().map { it.id })
        assertEquals(listOf(4L), db.libraryAlbumDao().queuedAlbumLikes("a", listOf("al1", "al2")).map { it.timestamp })
        assertTrue(db.libraryArtistDao().queuedArtistLikes("a", listOf("ar1")).isEmpty())
        // A new row of the album list takes the server's value, not a refused like.
        val kept = keptStars(listOf("al1", "al2"), { emptyList<StoredStar>() }, { db.libraryAlbumDao().queuedAlbumLikes("a", it) }, { it.albumId })
        assertEquals(mapOf<String, Long?>("al2" to 4L), kept)
    }

    @Test fun aPlaybackRefreshShowsTheServersStateNotARefusedLike() = runBlocking {
        db.favoriteDao().insert(Favorite(9, "s", null, null, true, "a", "SUBSONIC_50"))
        val song = Child("s").apply { title = "s"; starred = Date(777) }
        assertTrue(savePlaybackSong(db, "a", "s", song, RatingConfirmationVersion.current("a")) { true })
        assertEquals(777L, starred("s"))
        // A queued (not refused) unlike still wins over the server's value.
        db.favoriteDao().insert(Favorite(10, "s", null, null, false, "a"))
        assertTrue(savePlaybackSong(db, "a", "s", song, RatingConfirmationVersion.current("a")) { true })
        assertNull(starred("s"))
    }
}
