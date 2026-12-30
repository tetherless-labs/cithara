package com.gesaracino.cithara.subsonic

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.App
import com.gesaracino.cithara.specification.KnownDeviation
import com.gesaracino.cithara.specification.SpecificationRule
import com.gesaracino.cithara.testutil.subsonic.HeldRead
import com.gesaracino.cithara.testutil.subsonic.HttpCacheOwner
import com.gesaracino.cithara.testutil.subsonic.SubsonicClientRule
import com.gesaracino.cithara.testutil.subsonic.isDeviceOnline
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.SocketPolicy
import okhttp3.ExperimentalOkHttpApi
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.net.InetAddress

/**
 * A screen is opened, or the network returns, and the plain read of a list is answered with nothing usable: the list
 * stored before stays and is what offline shows. The real client and its cache on disk; for every stored read.
 */
@OptIn(ExperimentalOkHttpApi::class)
@RunWith(AndroidJUnit4::class)
class FailedOpeningKeepsStoredListTest {
    private val mock = MockWebServer()

    @get:Rule
    val subsonic = SubsonicClientRule.forMockServer(mock)

    @get:Rule
    val specification = SpecificationRule()

    @Before
    fun start() = mock.start(InetAddress.getByName("127.0.0.1"), 0)

    @After
    fun stop() = mock.shutdown()

    // ---- the answers that replace the stored list today

    // What is recorded as kept today, read by read: a change in any of them is not the known deviation.
    @Test
    @KnownDeviation("BS-000-103",
        "BS-000-103: .*after an error inside an ok status, kept instead: PODCASTS=status-failed, " +
            "NEWEST_PODCASTS=status-failed, SHARES=status-failed, MUSIC_FOLDERS=status-failed, INDEXES=status-failed, " +
            "MUSIC_DIRECTORY=status-failed, SIMILAR_SONGS=status-failed, SIMILAR_SONGS_2=status-failed$")
    fun anErrorInsideAnOkStatusLeavesTheStoredList() =
        eachKeeps("an error inside an ok status") { answer(FAILED) }

    @Test
    @KnownDeviation("BS-000-103",
        "BS-000-103: .*after a 404, kept instead: PODCASTS=kept-without-list\\(404\\), " +
            "NEWEST_PODCASTS=kept-without-list\\(404\\), SHARES=kept-without-list\\(404\\), " +
            "MUSIC_FOLDERS=kept-without-list\\(404\\), INDEXES=kept-without-list\\(404\\), " +
            "MUSIC_DIRECTORY=kept-without-list\\(404\\), SIMILAR_SONGS=kept-without-list\\(404\\), " +
            "SIMILAR_SONGS_2=kept-without-list\\(404\\)$")
    fun aNotFoundAnswerLeavesTheStoredList() = eachKeeps("a 404") { answer("not found", 404) }

    @Test
    @KnownDeviation("BS-000-103",
        "BS-000-103: .*after a 501, kept instead: PODCASTS=kept-without-list\\(501\\), " +
            "NEWEST_PODCASTS=kept-without-list\\(501\\), SHARES=kept-without-list\\(501\\), " +
            "MUSIC_FOLDERS=kept-without-list\\(501\\), INDEXES=kept-without-list\\(501\\), " +
            "MUSIC_DIRECTORY=kept-without-list\\(501\\), SIMILAR_SONGS=kept-without-list\\(501\\), " +
            "SIMILAR_SONGS_2=kept-without-list\\(501\\)$")
    fun aNotImplementedAnswerLeavesTheStoredList() = eachKeeps("a 501") { answer("not implemented", 501) }

    @Test
    @KnownDeviation("BS-000-103",
        "BS-000-103: .*after an answer without the container, kept instead: PODCASTS=kept-without-list\\(200\\), " +
            "NEWEST_PODCASTS=kept-without-list\\(200\\), SHARES=kept-without-list\\(200\\), " +
            "MUSIC_FOLDERS=kept-without-list\\(200\\), INDEXES=kept-without-list\\(200\\), " +
            "MUSIC_DIRECTORY=kept-without-list\\(200\\), SIMILAR_SONGS=kept-without-list\\(200\\), " +
            "SIMILAR_SONGS_2=kept-without-list\\(200\\)$")
    fun anAnswerWithoutTheContainerLeavesTheStoredList() = eachKeeps("an answer without the container") { answer(ok("")) }

    /** Undefined in the protocol: only Gonic's empty podcast lists count as empty, which this server is not. */
    @Test
    @KnownDeviation("BS-000-103",
        "BS-000-103: .*after a list sent as null, kept instead: PODCASTS=kept-without-list\\(200\\), " +
            "NEWEST_PODCASTS=kept-without-list\\(200\\), SHARES=kept-without-list\\(200\\)$")
    fun aListSentAsNullLeavesTheStoredList() =
        eachKeeps("a list sent as null", listOf(HeldRead.PODCASTS, HeldRead.NEWEST_PODCASTS, HeldRead.SHARES)) {
            answer(ok(""","${NULL_LISTS.getValue(it)}"""))
        }

    // ---- what the app does today as the rule asks

    @Test
    fun aServerErrorOrACutOffAnswerLeavesTheStoredList() {
        eachKeeps("a 500") { answer("broken", 500) }
        eachKeeps("a cut off answer") {
            MockResponse.Builder().addHeader("Content-Type", "application/json").body(it.answer("b"))
                .socketPolicy(SocketPolicy.DisconnectDuringResponseBody).build()
        }
    }

    /** A container without its list is an empty list, so it replaces the stored one: no entry is left to name. */
    @Test
    fun anEmptyContainerReplacesTheStoredList() = HeldRead.values().forEach { read ->
        assertEquals("$read", "kept-without-list(200)", keptAfter(read, answer(ok(""","${EMPTY.getValue(read)}"""))))
    }

    @Test
    fun gonicsEmptyPodcastListSentAsNullReplacesTheStoredList() =
        listOf(HeldRead.PODCASTS, HeldRead.NEWEST_PODCASTS).forEach { read ->
            val empty = ok(""","type":"gonic","${NULL_LISTS.getValue(read)}""")
            assertEquals("$read", "kept-without-list(200)", keptAfter(read, answer(empty)))
        }

    // ---- the scenario

    private fun ok(members: String) = """{"subsonic-response":{"status":"ok","version":"1.16.1"$members}}"""

    private fun answer(body: String, code: Int = 200) =
        MockResponse.Builder().code(code).addHeader("Content-Type", "application/json").body(body).build()

    /** The plain read of [read], answered with [answer]; a failed call is what an opening may get too. */
    private fun open(read: HeldRead, answer: MockResponse) {
        val asked = mock.requestCount
        mock.enqueue(answer)
        runCatching { read.call(subsonic.client(), refresh = false).execute() }
        assertTrue("$read: the opening asked the server", mock.requestCount > asked)
    }

    private fun offline(read: HeldRead): String {
        HttpCacheOwner.endProcess()
        isDeviceOnline(false)
        try {
            val asked = mock.requestCount
            val kept = read.stored(subsonic.client())
            assertEquals("$read: an offline read sends nothing", asked, mock.requestCount)
            return kept
        } finally {
            isDeviceOnline(true)
        }
    }

    /** List "a" is stored by an opening, the next opening is answered with [failure]: what offline then shows. */
    private fun keptAfter(read: HeldRead, failure: MockResponse): String {
        HttpCacheOwner.endProcess()
        App.getContext().cacheDir.listFiles()?.forEach { it.deleteRecursively() }
        open(read, answer(read.answer("a")))
        assertEquals("$read: the scenario needs list a stored", "a", offline(read))
        open(read, failure)
        return offline(read)
    }

    private fun eachKeeps(
        what: String,
        reads: List<HeldRead> = HeldRead.values().toList(),
        failure: (HeldRead) -> MockResponse,
    ) {
        val wrong = reads.mapNotNull { read ->
            val kept = keptAfter(read, failure(read))
            if (kept == "a") null else "$read=$kept"
        }
        assertTrue("BS-000-103: a failed opening must leave the stored list a; after $what, kept instead: " +
            wrong.joinToString(), wrong.isEmpty())
    }

    private companion object {
        const val FAILED = """{"subsonic-response":{"status":"failed","version":"1.16.1","error":{"code":0,"message":"x"}}}"""

        /** For each read, the container with an empty list: without the list in it. */
        val EMPTY = mapOf(
            HeldRead.PODCASTS to """podcasts":{}""",
            HeldRead.NEWEST_PODCASTS to """newestPodcasts":{}""",
            HeldRead.SHARES to """shares":{}""",
            HeldRead.MUSIC_FOLDERS to """musicFolders":{}""",
            HeldRead.INDEXES to """indexes":{}""",
            HeldRead.MUSIC_DIRECTORY to """directory":{"id":"d1"}""",
            HeldRead.SIMILAR_SONGS to """similarSongs":{}""",
            HeldRead.SIMILAR_SONGS_2 to """similarSongs2":{}""",
        )

        val NULL_LISTS = mapOf(
            HeldRead.PODCASTS to """podcasts":{"channel":null}""",
            HeldRead.NEWEST_PODCASTS to """newestPodcasts":{"episode":null}""",
            HeldRead.SHARES to """shares":{"share":null}""",
        )
    }
}
