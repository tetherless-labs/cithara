package com.gesaracino.cithara.subsonic

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.App
import com.gesaracino.cithara.specification.KnownDeviation
import com.gesaracino.cithara.specification.SpecificationRule
import com.gesaracino.cithara.testutil.subsonic.HeldDispatcher
import com.gesaracino.cithara.testutil.subsonic.HeldRead
import com.gesaracino.cithara.testutil.subsonic.HttpCacheOwner
import com.gesaracino.cithara.testutil.subsonic.Planned
import com.gesaracino.cithara.testutil.subsonic.Running
import com.gesaracino.cithara.testutil.subsonic.SubsonicClientRule
import com.gesaracino.cithara.testutil.subsonic.isDeviceOnline
import mockwebserver3.MockWebServer
import okhttp3.ExperimentalOkHttpApi
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.net.InetAddress
import java.util.concurrent.TimeUnit

/**
 * The list kept for offline use is that of the newest read that brought one, whatever the order of the answers: the real
 * client and its cache on disk, and a server that holds its answers until the test lets them go. Each case runs for
 * every stored read, and what is kept is read without a network, in the same process and in the next one.
 *
 * In every case "a" is the answer of the read asked first, "b" of the one asked after it, "0" one stored before both.
 */
@OptIn(ExperimentalOkHttpApi::class)
@RunWith(AndroidJUnit4::class)
class LateStoredAnswerTest {
    private val mock = MockWebServer()
    private val other = MockWebServer()
    private val server = HeldDispatcher()
    private val otherServer = HeldDispatcher()

    @get:Rule
    val subsonic = SubsonicClientRule.forMockServer(mock)

    @get:Rule
    val specification = SpecificationRule()

    @Before
    fun start() {
        mock.dispatcher = server
        mock.start(InetAddress.getByName("127.0.0.1"), 0)
        other.dispatcher = otherServer
        other.start(InetAddress.getByName("127.0.0.1"), 0)
    }

    @After
    fun stop() {
        mock.shutdown()
        other.shutdown()
    }

    // ---- an older answer never replaces a newer stored list

    // What is recorded as kept today, read by read: a change in any of them is not the known deviation.
    @Test
    @KnownDeviation("BS-000-104",
        "BS-000-104: .*expected b, kept instead: PODCASTS=a, NEWEST_PODCASTS=a, SHARES=a, MUSIC_FOLDERS=a, " +
            "INDEXES=a, MUSIC_DIRECTORY=a$")
    fun anOlderPlainAnswerDoesNotReplaceARefresh() =
        eachKeeps("b", NEWER, refreshed) { olderLast(it, first = false, second = true) }

    @Test
    @KnownDeviation("BS-000-104",
        "BS-000-104: .*expected b, kept instead: PODCASTS=a, NEWEST_PODCASTS=a, SHARES=a, MUSIC_FOLDERS=a, " +
            "INDEXES=a, MUSIC_DIRECTORY=a$")
    fun anOlderRefreshDoesNotReplaceAPlainRead() =
        eachKeeps("b", NEWER, refreshed) { olderLast(it, first = true, second = false) }

    @Test
    @KnownDeviation("BS-000-104",
        "BS-000-104: .*expected b, kept instead: PODCASTS=a, NEWEST_PODCASTS=a, SHARES=a, MUSIC_FOLDERS=a, " +
            "INDEXES=a, MUSIC_DIRECTORY=a$")
    fun anOlderRefreshDoesNotReplaceANewerRefresh() =
        eachKeeps("b", NEWER, refreshed) { olderLast(it, first = true, second = true) }

    @Test
    @KnownDeviation("BS-000-104",
        "BS-000-104: .*expected b, kept instead: PODCASTS=a, NEWEST_PODCASTS=a, SHARES=a, MUSIC_FOLDERS=a, " +
            "INDEXES=a, MUSIC_DIRECTORY=a, SIMILAR_SONGS=a, SIMILAR_SONGS_2=a$")
    fun anOlderPlainAnswerDoesNotReplaceANewerPlainOne() =
        eachKeeps("b", NEWER) { olderLast(it, first = false, second = false) }

    @Test
    @KnownDeviation("BS-000-104",
        "BS-000-104: .*expected b, kept instead: PODCASTS=status-failed, NEWEST_PODCASTS=status-failed, " +
            "SHARES=status-failed, MUSIC_FOLDERS=status-failed, INDEXES=status-failed, MUSIC_DIRECTORY=status-failed, " +
            "SIMILAR_SONGS=status-failed, SIMILAR_SONGS_2=status-failed$")
    fun anOlderFailureDoesNotReplaceANewerList() =
        eachKeeps("b", NEWER) { olderLast(it, first = false, second = it.hasRefresh, older = Planned(FAILED)) }

    @Test
    @KnownDeviation("BS-000-104",
        "BS-000-104: .*expected c, kept instead: PODCASTS=a, NEWEST_PODCASTS=a, SHARES=a, MUSIC_FOLDERS=a, " +
            "INDEXES=a, MUSIC_DIRECTORY=a$")
    fun ofThreeReadsTheNewestIsKept() = eachKeeps("c", NEWER, refreshed) { read ->
        val one = Sent(read, false, Planned(read.answer("a")))
        val two = Sent(read, true, Planned(read.answer("b")))
        val three = Sent(read, true, Planned(read.answer("c")))
        assertEquals("b", two.complete())
        assertEquals("c", three.complete())
        assertEquals("a", one.complete())
    }

    @Test
    @KnownDeviation("BS-000-104",
        "BS-000-104: .*expected b, kept instead: PODCASTS=a, NEWEST_PODCASTS=a, SHARES=a, MUSIC_FOLDERS=a, " +
            "INDEXES=a, MUSIC_DIRECTORY=a, SIMILAR_SONGS=a, SIMILAR_SONGS_2=a$")
    fun aNewerAnswerIsKeptWhileAnOlderOneIsStillRead() = eachKeeps("b", NEWER) { read ->
        val one = Sent(read, false, Planned(read.answer("a"), holdBody = true))
        val two = Sent(read, read.hasRefresh, Planned(read.answer("b")))
        one.halfOfTheBody()
        untilAnEntryIsBeingWritten()
        assertEquals("b", two.complete())
        assertEquals("a", one.complete())
    }

    /** As above, but nothing overlapped yet when the older answer began. */
    @Test
    @KnownDeviation("BS-000-104",
        "BS-000-104: .*expected b, kept instead: PODCASTS=a, NEWEST_PODCASTS=a, SHARES=a, MUSIC_FOLDERS=a, " +
            "INDEXES=a, MUSIC_DIRECTORY=a, SIMILAR_SONGS=a, SIMILAR_SONGS_2=a$")
    fun aNewerReadThatStartsWhileAnOlderAnswerIsReadIsKept() = eachKeeps("b", NEWER) { read ->
        val one = Sent(read, false, Planned(read.answer("a"), holdBody = true))
        one.halfOfTheBody()
        untilAnEntryIsBeingWritten()
        val two = Sent(read, read.hasRefresh, Planned(read.answer("b")))
        assertEquals("b", two.complete())
        assertEquals("a", one.complete())
    }

    /** The newer read is a 304: it brings the list "0" again, so "0" is newer than what the older read brings. */
    @Test
    @KnownDeviation("BS-000-104",
        "BS-000-104: .*expected 0, kept instead: PODCASTS=a, NEWEST_PODCASTS=a, SHARES=a, MUSIC_FOLDERS=a, " +
            "INDEXES=a, MUSIC_DIRECTORY=a, SIMILAR_SONGS=a, SIMILAR_SONGS_2=a$")
    fun aCopyThatANewerReadConfirmedIsNotReplacedByAnOlderAnswer() = eachKeeps("0", NEWER) { read ->
        Sent(read, false, Planned(read.answer("0"), headers = ETAG)).complete()
        val one = Sent(read, false, Planned(read.answer("a")))
        val two = Sent(read, false, Planned("", code = 304))
        assertEquals("0", two.complete())
        assertEquals("a", one.complete())
    }

    @Test
    fun aLate304DoesNotBringTheEarlierCopyBack() = eachKeeps("b", NEWER, refreshed) { read ->
        Sent(read, false, Planned(read.answer("0"), headers = ETAG)).complete()
        val one = Sent(read, false, Planned("", code = 304))
        val two = Sent(read, true, Planned(read.answer("b")))
        assertEquals("b", two.complete())
        assertEquals("0", one.complete())
    }

    // ---- a newer read that brings nothing

    @Test
    fun theOlderAnswerIsKeptWhenTheNewerReadBringsNoList() {
        val newer = mapOf<String, (HeldRead) -> Planned>(
            "500" to { Planned("{}", code = 500) },
            "404" to { Planned("{}", code = 404) },
            "error on 200" to { Planned(FAILED) },
            "no list" to { Planned("""{"subsonic-response":{"status":"ok","version":"1.16.1"}}""") },
            "cut off" to { Planned(it.answer("b"), cut = true) },
            "no-store" to { Planned(it.answer("b"), headers = mapOf("Cache-Control" to "no-store")) },
        )
        for ((what, plan) in newer) {
            eachKeeps("a", "BS-000-105: the older list must stay when the newer read brings nothing ($what)") { read ->
                val one = Sent(read, false, Planned(read.answer("a")))
                Sent(read, read.hasRefresh, plan(read)).complete()
                assertEquals("a", one.complete())
            }
        }
    }

    @Test
    @KnownDeviation("BS-000-105",
        "BS-000-105: .*expected a, kept instead: PODCASTS=none, NEWEST_PODCASTS=none, SHARES=none, MUSIC_FOLDERS=none, " +
            "INDEXES=none, MUSIC_DIRECTORY=none, SIMILAR_SONGS=none, SIMILAR_SONGS_2=none$")
    fun anOlderAnswerThatCameWhileTheNewerWasReadIsKeptWhenThatOneIsCutOff() =
        eachKeeps("a", "BS-000-105: the older good list must be stored when the newer read is cut off") { read ->
            val one = Sent(read, false, Planned(read.answer("a")))
            val two = Sent(read, false, Planned(read.answer("b"), holdBody = true, cutHeldBody = true))
            two.halfOfTheBody()
            untilAnEntryIsBeingWritten()
            assertEquals("a", one.complete())
            assertEquals("failed", two.complete())
        }

    // ---- what the order of the answers must not touch

    @Test
    fun aServerThatForbidsStoringIsObeyedInEveryOrder() =
        eachKeeps("none", "BS-000-106: nothing is kept of an answer marked do not store") { read ->
            val no = mapOf("Cache-Control" to "no-cache, no-store, must-revalidate")
            val one = Sent(read, false, Planned(read.answer("a"), headers = no))
            val two = Sent(read, read.hasRefresh, Planned(read.answer("b"), headers = no))
            assertEquals("b", two.complete())
            assertEquals("a", one.complete())
        }

    @Test
    fun anotherAccountsNewerAnswerDoesNotKeepThisOnesAway() = HeldRead.values().forEach { read ->
        wipe()
        val first = subsonic.client()
        val second = subsonic.client(subsonic.server().copy(serverId = "second", username = "other"))
        val one = Sent(read, false, Planned(read.answer("a")), first)
        val two = Sent(read, read.hasRefresh, Planned(read.answer("b")), second)
        assertEquals("b", two.complete())
        assertEquals("a", one.complete())
        assertEquals("$read, first account", "a", keptOffline(read) { subsonic.client() })
        assertEquals("$read, second account", "b",
            keptOffline(read) { subsonic.client(subsonic.server().copy(serverId = "second", username = "other")) })
    }

    @Test
    fun anotherServersNewerAnswerDoesNotKeepThisOnesAway() = HeldRead.values().forEach { read ->
        wipe()
        val elsewhere = { subsonic.client(subsonic.server().copy(serverId = "second", address = "http://127.0.0.1:${other.port}")) }
        val one = Sent(read, false, Planned(read.answer("a")))
        val two = Sent(read, read.hasRefresh, Planned(read.answer("b")), elsewhere(), otherServer)
        assertEquals("b", two.complete())
        assertEquals("a", one.complete())
        assertEquals("$read, first server", "a", keptOffline(read) { subsonic.client() })
        assertEquals("$read, second server", "b", keptOffline(read, elsewhere))
    }

    /** The automatic reads: an opening leaves a copy, and the next one (a reconnect) replaces it. */
    @Test
    fun readsThatDoNotOverlapAreEachKept() = HeldRead.values().forEach { read ->
        wipe()
        fun step(mark: String, refresh: Boolean) {
            assertEquals(mark, Sent(read, refresh, Planned(read.answer(mark))).complete())
            assertEquals("$read", mark, keptOffline(read) { subsonic.client() })
        }
        step("a", false)
        step("b", false)
        if (read.hasRefresh) step("c", true)
        step("d", false)
    }

    // ---- the scenario's parts

    /** A request that has reached the server, which holds its answer. */
    private inner class Sent(
        read: HeldRead,
        refresh: Boolean,
        private val plan: Planned,
        client: Subsonic = subsonic.client(),
        at: HeldDispatcher = server,
    ) {
        init { at.plan.add(plan) }
        private val running = Running(read.call(client, refresh), read)
        init { check(plan.arrived.await(20, TimeUnit.SECONDS)) { "the request did not arrive" } }
        fun complete(): String { plan.answer(); plan.finishBody(); return running.await() }
        fun halfOfTheBody() { plan.answer(); check(plan.halfSent.await(20, TimeUnit.SECONDS)) }
    }

    /**
     * The server has sent half of a body; the client opens its cache entry a moment later, and what another answer then
     * finds depends on it: wait until the entry shows. A client that reads a whole answer before it stores it never
     * shows one, and the case then goes on after the bound.
     */
    private fun untilAnEntryIsBeingWritten() {
        val bound = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (System.nanoTime() < bound && App.getContext().cacheDir.listFiles().orEmpty().none { it.name.endsWith(".1.tmp") }) {
            Thread.yield()
        }
    }

    /** The read asked first is answered last. */
    private fun olderLast(read: HeldRead, first: Boolean, second: Boolean, older: Planned = Planned(read.answer("a"))) {
        val one = Sent(read, first, older)
        val two = Sent(read, second, Planned(read.answer("b")))
        assertEquals("b", two.complete())
        one.complete()
    }

    private val refreshed = HeldRead.values().filter { it.hasRefresh }

    private fun wipe() {
        HttpCacheOwner.endProcess()
        App.getContext().cacheDir.listFiles()?.forEach { it.deleteRecursively() }
    }

    /** What is kept of [read], read without a network in this process and in the next one, with no request. */
    private fun keptOffline(read: HeldRead, client: () -> Subsonic): String {
        isDeviceOnline(false)
        try {
            val asked = mock.requestCount + other.requestCount
            val now = read.stored(client())
            HttpCacheOwner.endProcess()
            val next = read.stored(client())
            assertEquals("$read: an offline read sends nothing", asked, mock.requestCount + other.requestCount)
            return if (now == next) now else "$now, after a restart $next"
        } finally {
            isDeviceOnline(true)
        }
    }

    /**
     * Runs [scenario] for every read, each on an empty cache, and fails once with all the reads that kept something else
     * than [expected]. A step of a scenario that fails ends the test at once, with its own message.
     */
    private fun eachKeeps(
        expected: String,
        rule: String,
        reads: List<HeldRead> = HeldRead.values().toList(),
        scenario: (HeldRead) -> Unit,
    ) {
        val wrong = reads.mapNotNull { read ->
            wipe()
            scenario(read)
            val kept = keptOffline(read) { subsonic.client() }
            if (kept == expected) null else "$read=$kept"
        }
        assertTrue("$rule; expected $expected, kept instead: ${wrong.joinToString()}", wrong.isEmpty())
    }

    private companion object {
        const val FAILED = """{"subsonic-response":{"status":"failed","version":"1.16.1","error":{"code":0,"message":"x"}}}"""
        val ETAG = mapOf("ETag" to "\"zero\"")

        const val NEWER = "BS-000-104: the list of the read asked later must be kept for offline use"
    }
}
