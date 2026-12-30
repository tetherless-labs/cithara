package com.gesaracino.cithara.viewmodel

import android.app.Application
import android.os.Looper
import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import androidx.lifecycle.MutableLiveData
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.repository.ArtistRepository
import com.gesaracino.cithara.repository.SavedSongsSource
import com.gesaracino.cithara.repository.SongRepository
import com.gesaracino.cithara.specification.Observation
import com.gesaracino.cithara.specification.SpecificationRule
import com.gesaracino.cithara.subsonic.models.Child
import com.gesaracino.cithara.subsonic.models.Genre
import com.gesaracino.cithara.testutil.subsonic.SubsonicClientRule
import com.gesaracino.cithara.util.Constants
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.ExperimentalOkHttpApi
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import java.net.InetAddress
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.function.Consumer

/**
 * The later pages of a genre after a pull, where the server called its earlier answers still valid. Recorded only: the
 * view model and the repository over the app's client, and for three further pages the requests the server got and
 * whether the songs shown are those of the answers from before the pull.
 */
@OptIn(ExperimentalOkHttpApi::class)
@RunWith(AndroidJUnit4::class)
class GenreLaterPagesAfterPullTest {
    private val mock = MockWebServer()

    @get:Rule
    val subsonic = SubsonicClientRule.forMockServer(mock)

    @get:Rule
    val instantTaskExecutor = InstantTaskExecutorRule()

    @get:Rule
    val specification = SpecificationRule()

    @Volatile private var version = "before"
    private val requests = CopyOnWriteArrayList<String>()

    private val noSavedSongs = object : SavedSongsSource {
        override fun forGenres(names: List<String>, callback: Consumer<List<Child>>) = callback.accept(emptyList())
        override fun forYears(from: Int, to: Int, callback: Consumer<List<Child>>) = callback.accept(emptyList())
        override fun topSongsOf(artistId: String, callback: Consumer<List<Child>>) = callback.accept(emptyList())
    }

    @Before
    fun startServer() {
        mock.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val url = request.requestUrl!!
                val operation = url.pathSegments.last()
                val offset = url.queryParameter("offset")?.toInt() ?: 0
                requests += "$operation $offset"
                val container = if (operation == "getRandomSongs") "randomSongs" else "songsByGenre"
                val songs = (0 until PAGE).joinToString(",") { """{"id":"$version-$offset-$it"}""" }
                val response = MockResponse.Builder().addHeader("Content-Type", "application/json")
                    .body("""{"subsonic-response":{"status":"ok","version":"1.16.1","$container":{"song":[$songs]}}}""")
                if (operation == "getSongsByGenre") response.addHeader("Cache-Control", "max-age=3600")
                return response.build()
            }
        }
        mock.start(InetAddress.getByName("127.0.0.1"), 0)
        subsonic.signIn()
    }

    @After
    fun stopServer() = mock.shutdown()

    private fun await(what: String, condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (true) {
            shadowOf(Looper.getMainLooper()).idle()
            if (condition()) return
            check(System.nanoTime() < deadline) { "Timed out: $what $requests" }
            Thread.sleep(10)
        }
    }

    private fun page(): SongListPageViewModel {
        val model = SongListPageViewModel(
            ApplicationProvider.getApplicationContext<Application>(), SongRepository(), ArtistRepository(),
            MutableLiveData(false), 0L, noSavedSongs, pullEnvironment(),
        )
        model.title = Constants.MEDIA_BY_GENRE
        model.genre = Genre("Rock")
        // The first page as large as a later one, so that three later pages can be asked for.
        model.maxNumberByGenre = PAGE
        model.songList.observeForever { }
        model.openList()
        await("the first page") { model.songList.value?.size == PAGE }
        return model
    }

    private fun SongListPageViewModel.scrollOnce() {
        val size = songList.value!!.size
        getSongsByPage()
        await("the page at $size") { !isLoadingMore && songList.value!!.size == size + PAGE }
    }

    @Test
    @Observation("BS-000-216", "later pages of a genre after a pull, the earlier answers declared valid")
    fun laterPagesAfterAPull() {
        val model = page()
        repeat(3) { model.scrollOnce() }
        assertEquals("the three pages were asked for before the pull", 3, requests.count { it.startsWith("getSongsByGenre") })

        version = "after"
        var result: PullResult? = null
        model.pull.pullAndReport { result = it }
        await("the pull") { result != null }
        assertEquals(PullResult.DONE, result)
        assertEquals("after-0-0", model.songList.value!!.first().id)

        for (number in 1..3) {
            val asked = requests.size
            model.scrollOnce()
            val shown = model.songList.value!![number * PAGE].id.substringBefore('-')
            specification.record("page at offset ${number * PAGE}: ${requests.size - asked} requests, songs of the answer $shown the pull")
        }
    }

    private companion object {
        const val PAGE = 100
    }
}
