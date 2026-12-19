package com.gesaracino.cithara.repository

import android.os.Looper
import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import androidx.lifecycle.LiveData
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.testutil.subsonic.RequestAssertions
import com.gesaracino.cithara.testutil.subsonic.SubsonicClientRule
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.ExperimentalOkHttpApi
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import java.net.InetAddress
import java.util.concurrent.TimeUnit

/**
 * API-002 (F-15), the decade song list: LMS ignores `fromYear` and `toYear` of `getRandomSongs` and answers random songs
 * of every year, so with the rule active ([SongRepository.genreSampleNeedsSongsByGenre], the LMS rule of
 * `ServerPolicies.LMS_RANDOM_SONGS_IGNORES_GENRE_YEARS]) [SongRepository.getRandomSample] keeps only the songs of the
 * asked years (both ends included, as the Subsonic API defines them). With the rule inactive (every other server) the
 * answer is passed on as it came, and a sample with no years is never filtered.
 *
 * Nothing here prints or asserts a credential value.
 */
@OptIn(ExperimentalOkHttpApi::class) // mockwebserver3 is experimental in OkHttp 5.0.0-alpha.14
@RunWith(AndroidJUnit4::class)
class SongRepositoryYearSampleTest {
    @get:Rule
    val instantTaskExecutorRule = InstantTaskExecutorRule()

    private val mock = MockWebServer()

    @get:Rule
    val subsonic = SubsonicClientRule.forMockServer(mock)

    @Before
    fun startServer() {
        mock.start(InetAddress.getByName("127.0.0.1"), 0)
        subsonic.signIn()
    }

    @After
    fun stopServer() {
        mock.shutdown()
    }

    /** What an LMS-like server answers: random songs of every year (one has no year). */
    private fun enqueueEveryYear() {
        val years = listOf(1965, 1969, 1970, 1975, 1979, 1980, 1981, 2020)
        val songs = years.mapIndexed { i, y -> """{"id":"s$i","title":"T$i","isDir":false,"year":$y}""" } +
            """{"id":"none","title":"No year","isDir":false}"""
        mock.enqueue(
            MockResponse.Builder().addHeader("Content-Type", "application/json")
                .body("""{"subsonic-response":{"status":"ok","version":"1.16.1","randomSongs":{"song":[${songs.joinToString(",")}]}}}""")
                .build(),
        )
    }

    private fun <T> valueOf(live: LiveData<T>): T {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (live.value == null && System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(20)
        }
        assertNotNull("the page got no answer", live.value)
        return live.value!!
    }

    private fun sample(ruleActive: Boolean, from: Int?, to: Int?): List<String> {
        val outcomes = mutableListOf<Boolean>()
        val songs = valueOf(SongRepository { ruleActive }.getRandomSample(500, from, to) { outcomes += it })
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("one outcome, not a failure", listOf(false), outcomes)
        RequestAssertions.of(mock.takeRequest(5, TimeUnit.SECONDS)!!).operation("getRandomSongs")
        return songs.map { it.id }
    }

    @Test
    fun withTheRuleActiveOnlyTheSongsOfTheYearsStay() {
        enqueueEveryYear()
        // 1970 and 1980 are both in the range: toYear is inclusive.
        assertEquals(listOf("s2", "s3", "s4", "s5"), sample(true, 1970, 1980))
    }

    @Test
    fun withTheRuleActiveAnEmptyDecadeIsAnEmptyList() {
        enqueueEveryYear()
        assertEquals(emptyList<String>(), sample(true, 1900, 1910))
    }

    @Test
    fun withTheRuleInactiveTheAnswerIsPassedOnAsItCame() {
        enqueueEveryYear()
        assertEquals(9, sample(false, 1970, 1980).size)
    }

    @Test
    fun aSampleWithNoYearsIsNeverFiltered() {
        enqueueEveryYear()
        assertEquals(9, sample(true, null, null).size)
    }

    @Test
    fun theFilterKeepsTheRangeInclusiveAndDropsSongsWithoutAYear() {
        val songs = SongRepository.songsOfYears(
            listOf(
                com.gesaracino.cithara.subsonic.models.Child(id = "a", year = 1970),
                com.gesaracino.cithara.subsonic.models.Child(id = "b", year = 1980),
                com.gesaracino.cithara.subsonic.models.Child(id = "c", year = 1981),
                com.gesaracino.cithara.subsonic.models.Child(id = "d"),
                com.gesaracino.cithara.subsonic.models.Child(id = "e", year = 0),
            ),
            1970, 1980,
        )
        assertEquals(listOf("a", "b"), songs.map { it.id })
        assertFalse(songs.isEmpty())
    }
}
