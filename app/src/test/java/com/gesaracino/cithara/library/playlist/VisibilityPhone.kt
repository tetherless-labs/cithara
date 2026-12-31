package com.gesaracino.cithara.library.playlist

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.test.platform.app.InstrumentationRegistry
import com.gesaracino.cithara.core.coroutines.DispatcherProvider
import com.gesaracino.cithara.database.TestDatabases
import com.gesaracino.cithara.database.outbox.OutboxEntry
import com.gesaracino.cithara.library.outbox.OutboxWriteClient
import com.gesaracino.cithara.library.sync.ServerChangeCounter
import com.gesaracino.cithara.model.Server
import com.gesaracino.cithara.subsonic.Subsonic
import com.gesaracino.cithara.subsonic.SubsonicPreferences
import com.gesaracino.cithara.subsonic.models.Child
import com.gesaracino.cithara.subsonic.models.Playlist
import com.gesaracino.cithara.subsonic.profile.ServerProfile
import com.gesaracino.cithara.subsonic.profile.ServerProfileStore
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import java.lang.reflect.Proxy

/**
 * The phone's side of a test against a [SimulatedPlaylistServer]: an in-memory database, the outbox over it and the
 * stored type of the server. [restart] is a new outbox on the same database: nothing is remembered in memory.
 *
 * Tests make thousands of these in one JVM, so [close] ends what a phone and its server started. Threads left behind
 * stay for a minute and exhaust what one process may have.
 */
@OptIn(markerClass = [UnstableApi::class])
internal class VisibilityPhone(val server: SimulatedPlaylistServer, storedType: String? = server.kind.type) : AutoCloseable {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    val db = TestDatabases.inMemory(context)
    private val io = object : DispatcherProvider {
        override val main: CoroutineDispatcher = Dispatchers.IO
        override val default: CoroutineDispatcher = Dispatchers.IO
        override val io: CoroutineDispatcher = Dispatchers.IO
    }
    var changes = ServerChangeCounter()
        private set
    var now = 1_000_000L
    /** One for each start of the app; each builds its own HTTP client for the reads. */
    private val clients = mutableListOf<Subsonic>()
    var outbox: PlaylistMetadataOutbox
        private set

    init {
        server.start()
        storeType(storedType)
        db.serverDao().insertNew(Server(SERVER, SERVER, "user", "secret", "https://example.test", 0, false, null))
        db.playlistDao().insertFor(SERVER, Playlist(ID, server.name))
        outbox = newOutbox()
    }

    fun storeType(type: String?) {
        if (type == null) ServerProfileStore().remove(SERVER)
        else ServerProfileStore().put(SERVER, ServerProfile(type = type, refreshedAt = 1L))
    }

    private fun newOutbox(): PlaylistMetadataOutbox {
        val client = Subsonic(SubsonicPreferences().apply { serverUrl = server.url; username = "synthetic" })
        clients += client
        val retrofit = Retrofit.Builder().baseUrl(client.url).client(writes)
            .addConverterFactory(GsonConverterFactory.create()).build()
        return PlaylistMetadataOutbox(db, changes, PlaylistRevision(),
            OutboxWriteClient({ client }, { false }, { retrofit }, io), {}, { _, _ -> }, io) { now }
    }

    fun restart() {
        changes = ServerChangeCounter()
        outbox = newOutbox()
    }

    /** The phone loads the playlist's page: the visibility it then knows is [public], whatever the server holds. */
    fun knows(public: Boolean?, vararg songs: String = arrayOf("s1", "s2")) {
        PlaylistDetailStore(db).save(SERVER, Playlist(ID, server.name).apply { isUniversal = public; songCount = songs.size },
            songs.map(::Child))
    }

    fun rows(): List<OutboxEntry> = runBlocking { db.outboxDao().forKey(SERVER, PlaylistMetadataOutbox.key(ID)) }
    fun states(): List<String> = rows().map { it.state }

    /** One pass, with the time moved past any backoff. */
    fun send(): Boolean {
        now += 3_600_000L
        return runBlocking { outbox.run(SERVER) }
    }

    /** One change that names a new name and the visibility, as "Apply my edit" builds one. */
    fun renameAndSet(name: String, public: Boolean) =
        check(runBlocking { outbox.enqueue(SERVER, changes.current(SERVER), ID, name, public, null) })

    fun question(): PlaylistVisibilityQuestion? = PlaylistMetadataOutbox.visibilityQuestion(rows())

    /** The user's tap on "Apply and make public" or "Apply and make private" of the card that shows [token]. */
    fun choose(public: Boolean, token: List<String> = checkNotNull(question()).token, epoch: Long = changes.current(SERVER)) =
        runBlocking { outbox.chooseVisibility(SERVER, epoch, ID, token, public) }

    fun retry(index: Int = 0) = check(runBlocking { outbox.retry(rows()[index], changes.current(SERVER)) })
    fun discard(index: Int = 0) = check(runBlocking { outbox.discard(rows()[index], changes.current(SERVER)) })

    /** "Apply my edit" ([applyMine]) or "Use server version" for what waits. */
    fun resolve(applyMine: Boolean) = check(runBlocking {
        val head = rows().first()
        outbox.resolve(SERVER, changes.current(SERVER), ID, head.operationId, head.revision, applyMine)
    })

    /**
     * The process ends while the request of [row] is out: it is left as it was when claimed, as `sending`, and the app
     * starts again.
     */
    fun endedWhileSending(row: OutboxEntry = rows().first()) {
        runBlocking { db.outboxDao().put(row.copy(state = "sending")) }
        restart()
    }

    fun shownName() = db.playlistDao().getAllSync(SERVER).single().name
    fun shownVisibility() = db.playlistDao().getAllSync(SERVER).single().isUniversal

    /** The server's side and what still waits, in one line. */
    fun result() = "public=${server.public} name=${server.name} songs=${server.songs.joinToString(",")} " +
        "waiting=${states().joinToString(",")}"

    fun rename(name: String) = check(runBlocking { outbox.enqueue(SERVER, changes.current(SERVER), ID, name, null, null) })
    fun visibility(public: Boolean) = check(runBlocking { outbox.enqueue(SERVER, changes.current(SERVER), ID, null, public, null) })
    fun add(vararg songs: String, switch: Boolean = false, duplicates: Boolean = true) = check(runBlocking {
        outbox.enqueueTracks(SERVER, changes.current(SERVER), ID, "append", null, null, songs.map(::Child), null,
            makePublic = switch, allowDuplicates = duplicates)
    })
    fun remove(index: Int) = check(runBlocking {
        outbox.enqueueTracks(SERVER, changes.current(SERVER), ID, "remove", null, null, emptyList(), index, listOf(index))
    })
    fun reorder(vararg songs: String) = check(runBlocking {
        outbox.enqueueTracks(SERVER, changes.current(SERVER), ID, "replace", null, songs.map(::Child), emptyList(), null)
    })

    override fun close() {
        clients.forEach(::endReads)
        writes.connectionPool.evictAll()
        db.close()
        server.stop()
        ServerProfileStore().remove(SERVER)
    }

    /**
     * Ends the threads and connections of the client that [client] built for its playlist reads. The app gives no access
     * to it, so it is taken from the Retrofit service that holds it.
     */
    private fun endReads(client: Subsonic) {
        val reads = client.field("playlistClient") ?: return
        val handler = Proxy.getInvocationHandler(checkNotNull(reads.field("playlistService")))
        val retrofit = handler.javaClass.declaredFields.single { it.type == Retrofit::class.java }
            .apply { isAccessible = true }.get(handler) as Retrofit
        val http = retrofit.callFactory() as OkHttpClient
        http.dispatcher.executorService.shutdown()
        http.connectionPool.evictAll()
    }

    private fun Any.field(name: String): Any? = javaClass.getDeclaredField(name).apply { isAccessible = true }.get(this)

    companion object {
        const val SERVER = "a"
        const val ID = "p"
        /** The writes of every phone: a client of its own would prove nothing and keeps threads of its own. */
        private val writes = OkHttpClient()
    }
}
