package com.gesaracino.cithara.service

import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaSession
import com.gesaracino.cithara.App
import com.gesaracino.cithara.library.LibraryGraph
import com.gesaracino.cithara.library.server.ActiveServer
import com.gesaracino.cithara.model.Queue
import com.gesaracino.cithara.model.Server
import com.gesaracino.cithara.repository.QueueRepository
import com.gesaracino.cithara.util.Preferences
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.mockito.MockedConstruction
import org.mockito.Mockito
import java.util.concurrent.ExecutorService
import java.util.concurrent.TimeUnit

/** An account: a server entry, its address and user name. */
enum class Account(val id: String, val address: String, val user: String, val password: String = "secret") {
    SAME("srv", "https://example.invalid", "user"),
    PASSWORD_EDITED("srv", "https://example.invalid", "user", "changed"),
    OTHER_SERVER("other", "https://elsewhere.invalid", "user"),
    SECOND_ENTRY_OF_THE_SERVER("other", "https://example.invalid", "another-user"),
    USER_EDITED_IN_PLACE("srv", "https://example.invalid", "another-user"),
    ADDRESS_EDITED_IN_PLACE("srv", "https://elsewhere.invalid", "user");

    /** Whether it is the account the queue was cast for: the password is not part of it. */
    val theSameOne get() = this == SAME || this == PASSWORD_EDITED
}

/**
 * [CastSessionHarness] with a second server entry, and what is stored and waiting to be sent for each of the two.
 * The account in use is switched as the app switches it: the server id, the address and the user name.
 */
@UnstableApi
abstract class CastAccountHarness : CastSessionHarness() {
    protected val n = song("N", 900)
    private val partitions = listOf("srv", "other")

    /** Each save of the play queue for the server: "server id of the moment:song". */
    protected val queueSavesSent = mutableListOf<String>()
    private var queueRepositories: MockedConstruction<QueueRepository>? = null

    @Before
    fun accounts() {
        keepRecords = true
        keepQueueTimes = true
        App.getInstance().preferences.edit().putBoolean("queue_syncing", true).commit()
        io {
            LibraryGraph.database.serverDao().insertNew(Server("other", "other", "user", "secret", "https://elsewhere.invalid", 0, false, null))
            LibraryGraph.database.queueDao().insertAll(listOf(Queue("N", 3, 0, 0, null, server)) +
                listOf("A", "L", "M", "N").mapIndexed { i, id -> Queue(id, i, 0, 0, null, "other") })
        }
        // Every call still runs on a real repository: only the saves to the server are noted.
        val real = QueueRepository()
        queueRepositories = Mockito.mockConstruction(
            QueueRepository::class.java,
            Mockito.withSettings().defaultAnswer {
                if (it.method.name == "savePlayQueueToServer") queueSavesSent += "${ActiveServer.current()}:${it.arguments[0]}"
                it.method.invoke(real, *it.arguments)
            },
        )
    }

    @After
    fun closeRepositories() {
        queueRepositories?.close()
    }

    /** The session's player, which controllers drive. */
    protected fun session(): Player = (field(BaseMediaService::class.java, "mediaLibrarySession") as MediaSession).player

    protected fun use(account: Account) {
        activeServer.`when`<String?> { ActiveServer.current() }.thenReturn(account.id)
        Preferences.setPassword(account.password)
        signIn(account.address, account.user)
    }

    protected fun signOut() {
        activeServer.`when`<String?> { ActiveServer.current() }.thenReturn(null)
        Preferences.setServer(null)
        Preferences.setUser(null)
        Preferences.setPassword(null)
    }

    /** Everything queued to be written has been. */
    protected fun settle() {
        idle()
        for (of in partitions) io { kotlinx.coroutines.withTimeout(20_000) { com.gesaracino.cithara.repository.ResumeBookmarkSync.local.enqueue(of) {}.join() } }
        for ((owner, name) in listOf(QueueRepository::class.java to "dbExecutor",
            com.gesaracino.cithara.repository.ChronologyRepository::class.java to "SAVE_EXECUTOR")) {
            (owner.getDeclaredField(name).apply { isAccessible = true }.get(null) as ExecutorService).submit {}.get(20, TimeUnit.SECONDS)
        }
    }

    protected fun historyPlaysOf(of: String): List<String> {
        settle()
        return LibraryGraph.database.openHelper.readableDatabase
            .query("SELECT song_id FROM chronology_play WHERE server = ? ORDER BY song_id", arrayOf<Any>(of))
            .use { rows -> generateSequence { if (rows.moveToNext()) rows.getString(0) else null }.toList() }
    }

    /** What is stored and waiting to be sent of one server entry. */
    protected fun storedOf(of: String): String {
        settle()
        val history = io { LibraryGraph.database.chronologyDao().getLastPlayedSync(of, 100) }
        val queue = io { LibraryGraph.database.queueDao().getAllSimple(of) }
        return "outbox ${outbox(of)}\n" +
            "points ${listOf("A", "L", "M", "N").map { Preferences.resumePointForBookmark(of, it, it) }}\n" +
            "history ${history.map { "${it.id}|${it.artist}|${it.albumId}|${it.timestamp}" }}\n" +
            "plays ${historyPlaysOf(of)}\n" +
            "queue ${queue.map { "${it.id}|${it.lastPlay}|${it.playingChanged}" }}"
    }

    protected fun everything() = partitions.joinToString("\n") { "[$it] ${storedOf(it)}" }

    /** Nothing was recorded, sent or asked for since [forget], and [before] is still what is stored. */
    protected fun assertUnchanged(before: String, at: String = "") {
        assertEquals(at, before, everything())
        assertEquals("$at: effects, positions, completions, queue saves", "[] [] [] []", "$effects $saves $completed $queueSavesSent")
    }

    protected fun position(of: String, id: String): Long? {
        settle() // positions are saved off the main thread
        return Preferences.resumePointForBookmark(of, id, id)?.position
    }

    protected fun bookmarkKind(of: String, id: String): String? {
        settle()
        return outbox(of).singleOrNull { it.operationId == LibraryGraph.bookmarkDeletion.key(id) }?.kind
    }

    protected fun playsReported(of: String, atLeast: Int = 0): List<String> {
        settle()
        // A play report is saved off the main thread.
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (savedPlays(of).size < atLeast && System.nanoTime() < deadline) Thread.sleep(10)
        return savedPlays(of)
    }

    protected fun queueRow(of: String, id: String): Queue {
        settle()
        return io { LibraryGraph.database.queueDao().getAllSimple(of) }.single { it.id == id }
    }

    /** As [forget], with the queue saves, keeping the requests already sent: the receiver's answers repeat them. */
    protected fun forgetRecords() { saves.clear(); completed.clear(); effects.clear(); queueSavesSent.clear() }

    /** The account's own position of L and a history row of it, as it has them before the receiver comes back. */
    protected fun seedOwnState() {
        com.gesaracino.cithara.service.MediaManager.setResumePoint(l, 700_000)
        com.gesaracino.cithara.service.MediaManager.saveChronology(l)
        settle()
    }
}
