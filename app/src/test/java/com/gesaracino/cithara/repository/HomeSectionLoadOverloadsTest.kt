package com.gesaracino.cithara.repository

import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import com.gesaracino.cithara.App
import androidx.lifecycle.MutableLiveData
import com.gesaracino.cithara.database.AppDatabase
import com.gesaracino.cithara.database.library.dao.YearRange
import com.gesaracino.cithara.library.remote.FakeCall
import com.gesaracino.cithara.subsonic.Subsonic
import com.gesaracino.cithara.subsonic.api.albumsonglist.AlbumSongListClient
import com.gesaracino.cithara.subsonic.api.sharing.SharingClient
import com.gesaracino.cithara.subsonic.base.ApiResponse
import com.gesaracino.cithara.subsonic.models.AlbumID3
import com.gesaracino.cithara.subsonic.models.AlbumList2
import com.gesaracino.cithara.subsonic.models.Child
import com.gesaracino.cithara.subsonic.models.ResponseStatus
import com.gesaracino.cithara.subsonic.models.Share
import com.gesaracino.cithara.subsonic.models.Shares
import com.gesaracino.cithara.subsonic.models.Songs
import com.gesaracino.cithara.subsonic.models.SubsonicResponse
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.mockStatic
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.eq
import org.mockito.kotlin.whenever
import retrofit2.Call
import retrofit2.Response
import java.io.IOException
import java.util.Calendar
import java.util.function.Consumer

/**
 * The failure-signal overloads of the repositories behind the Home tab sections (the starred
 * sections read the starred repository instead, see StarredRepositoryTest). The retrofit
 * clients are mocked behind `App` (static mock), and [FakeCall] answers synchronously.
 *
 * Each overload is checked for: an empty answer (not failed), HTTP 500, `status=failed` and a
 * transport failure (all failed, and nothing is posted, so a section that has data keeps it).
 */
class HomeSectionLoadOverloadsTest {
    @get:Rule
    val instantTaskExecutorRule = InstantTaskExecutorRule()

    private val year = Calendar.getInstance().get(Calendar.YEAR)

    // ---- scripted answers

    private fun answer(status: String = ResponseStatus.OK, fill: SubsonicResponse.() -> Unit = {}): Call<ApiResponse> =
        FakeCall(Response.success(ApiResponse().apply { subsonicResponse.status = status; subsonicResponse.fill() }))

    private fun httpError(): Call<ApiResponse> =
        FakeCall(Response.error(500, "".toResponseBody("application/json".toMediaType())))

    private fun transportFailure(): Call<ApiResponse> = FakeCall(failure = IOException("offline"))

    /** The three ways a call fails. */
    private fun failures() = listOf(httpError(), answer(ResponseStatus.FAILED), transportFailure())

    private fun <T> withClients(
        random: Call<ApiResponse>? = null,
        albumList: Call<ApiResponse>? = null,
        firstAlbum: Call<ApiResponse>? = null,
        lastAlbum: Call<ApiResponse>? = null,
        shares: Call<ApiResponse>? = null,
        block: () -> T,
    ): T {
        val albumSongList = mock(AlbumSongListClient::class.java)
        random?.let { whenever(albumSongList.getRandomSongs(10, null, null)).thenReturn(it) }
        albumList?.let { whenever(albumSongList.getAlbumList2(eq("byYear"), eq(500), eq(0), anyOrNull(), anyOrNull())).thenReturn(it) }
        // getDecades: the oldest album (1900..now) and the newest one (now..1900), one result each.
        firstAlbum?.let { whenever(albumSongList.getAlbumList2(eq("byYear"), eq(1), eq(0), eq(1900), any())).thenReturn(it) }
        lastAlbum?.let { whenever(albumSongList.getAlbumList2(eq("byYear"), eq(1), eq(0), eq(year), eq(1900))).thenReturn(it) }
        val sharing = mock(SharingClient::class.java)
        shares?.let { whenever(sharing.shares).thenReturn(it) }
        val subsonic = mock(Subsonic::class.java)
        whenever(subsonic.albumSongListClient).thenReturn(albumSongList)
        whenever(subsonic.sharingClient).thenReturn(sharing)
        val database = mock(AppDatabase::class.java)

        mockStatic(App::class.java).use { app ->
            app.`when`<Subsonic> { App.getSubsonicClientInstance(false) }.thenReturn(subsonic)
            mockStatic(AppDatabase::class.java).use { db ->
                db.`when`<AppDatabase> { AppDatabase.getInstance() }.thenReturn(database)
                return block()
            }
        }
    }

    private fun outcomes() = mutableListOf<Boolean>()
    private fun MutableList<Boolean>.sink() = Consumer<Boolean> { this += it }

    private fun album(id: String, year: Int = 0) = AlbumID3(id = id, year = year)

    // ---- random songs (discover)

    @Test
    fun randomSampleEmptyAnswerIsNotFailed() {
        val seen = outcomes()
        val live = withClients(random = answer { randomSongs = Songs().apply { songs = emptyList() } }) {
            SongRepository().getRandomSample(10, null, null, seen.sink())
        }
        assertEquals(listOf(false), seen)
        assertEquals(emptyList<Child>(), live.value)
    }

    @Test
    fun randomSampleFailuresAreFailedAndPostNothing() {
        failures().forEach { call ->
            val seen = outcomes()
            val live = withClients(random = call) { SongRepository().getRandomSample(10, null, null, seen.sink()) }
            assertEquals(listOf(true), seen)
            assertNull(live.value)
        }
    }

    @Test
    fun randomSampleOnAServerWithoutTheOperationIsAnAnswerWithNoSongsNotAFailure() {
        // HTTP 501: the server does not have getRandomSongs. It has no songs to give, which is an answer.
        val seen = outcomes()
        val live = withClients(random = FakeCall(Response.error(501, "".toResponseBody("application/json".toMediaType())))) {
            SongRepository().getRandomSample(10, null, null, seen.sink())
        }
        assertEquals(listOf(false), seen)
        assertEquals(emptyList<Child>(), live.value)
    }

    @Test
    fun randomSampleOldSignatureStillPostsAnEmptyListOnAFailedAnswer() {
        val live = withClients(random = httpError()) { SongRepository().getRandomSample(10, null, null) }
        assertEquals(emptyList<Child>(), live.value)
    }

    // ---- albums by year (new releases)

    @Test
    fun albumsEmptyAnswerIsNotFailed() {
        val seen = outcomes()
        val live = withClients(albumList = answer { albumList2 = AlbumList2().apply { albums = emptyList() } }) {
            AlbumRepository().getAlbums("byYear", 500, year, year, seen.sink())
        }
        assertEquals(listOf(false), seen)
        assertEquals(emptyList<AlbumID3>(), live.value)
    }

    @Test
    fun albumsDeliverTheList() {
        val seen = outcomes()
        val live = withClients(albumList = answer { albumList2 = AlbumList2().apply { albums = listOf(album("x")) } }) {
            AlbumRepository().getAlbums("byYear", 500, year, year, seen.sink())
        }
        assertEquals(listOf(false), seen)
        assertEquals(listOf("x"), live.value!!.map { it.id })
    }

    @Test
    fun albumsFailuresAreFailedAndPostNothing() {
        failures().forEach { call ->
            val seen = outcomes()
            val live = withClients(albumList = call) { AlbumRepository().getAlbums("byYear", 500, year, year, seen.sink()) }
            assertEquals(listOf(true), seen)
            assertNull("the old signature posts an empty list here; the reporting one does not", live.value)
        }
    }

    @Test
    fun albumsOldSignatureStillStartsEmptyAndPostsAnEmptyListOnAFailure() {
        failures().forEach { call ->
            val live = withClients(albumList = call) { AlbumRepository().getAlbums("byYear", 500, year, year) }
            assertEquals(emptyList<AlbumID3>(), live.value)
        }
    }

    // ---- decades (flashback)

    private fun albumAnswer(vararg years: Int) = answer {
        albumList2 = AlbumList2().apply { albums = years.map { album("a$it", it) } }
    }

    /**
     * The decades of a repository whose cached catalogue has no album with a year (LIB-005): the two requests
     * are the fallback. The result is observed, as Home does, because the decades follow the catalogue.
     */
    private fun fallbackDecades(seen: MutableList<Boolean>, syncs: MutableList<String> = mutableListOf()) =
        AlbumRepository({ MutableLiveData(YearRange(null, null)) }, { syncs += "sync" })
            .getDecades(seen.sink())
            .also { it.observeForever { } }

    @Test
    fun decadesAreDeliveredAndNotFailed() {
        val seen = outcomes()
        val live = withClients(firstAlbum = albumAnswer(1974), lastAlbum = albumAnswer(2021)) { fallbackDecades(seen) }
        assertEquals(listOf(false), seen)
        assertEquals(listOf(1970, 1980, 1990, 2000, 2010, 2020), live.value)
    }

    @Test
    fun decadesOfAnEmptyLibraryAreNotFailedAndPostNothing() {
        val seen = outcomes()
        val live = withClients(firstAlbum = albumAnswer()) { fallbackDecades(seen) }
        assertEquals(listOf(false), seen)
        assertNull(live.value)
    }

    @Test
    fun decadesFailWhenTheFirstCallFailsAndReportOnce() {
        failures().forEach { call ->
            val seen = outcomes()
            // The transport failure still goes on to the second call, as before: its answer is ignored.
            val live = withClients(firstAlbum = call, lastAlbum = albumAnswer(2021)) { fallbackDecades(seen) }
            assertEquals(listOf(true), seen)
            assertNull(live.value)
        }
    }

    @Test
    fun decadesFailWhenTheSecondCallFails() {
        failures().forEach { call ->
            val seen = outcomes()
            val live = withClients(firstAlbum = albumAnswer(1974), lastAlbum = call) { fallbackDecades(seen) }
            assertEquals(listOf(true), seen)
            assertNull(live.value)
        }
    }

    // ---- decades from the cached catalogue (LIB-005)

    @Test
    fun decadesFromTheCachedCatalogueNeedNoRequestAndNoSync() {
        val seen = outcomes()
        val syncs = mutableListOf<String>()
        // No call is scripted: a request of the fallback would get no Call and fail the test.
        val live = withClients {
            AlbumRepository({ MutableLiveData(YearRange(1965, 2025)) }, { syncs += "sync" })
                .getDecades(seen.sink()).also { it.observeForever { } }
        }
        assertEquals(listOf(1960, 1970, 1980, 1990, 2000, 2010, 2020), live.value)
        assertEquals(listOf(false), seen)
        assertEquals(emptyList<String>(), syncs)
    }

    @Test
    fun decadesOfOneYearAreOneDecade() {
        val live = withClients {
            AlbumRepository({ MutableLiveData(YearRange(1999, 1999)) }, {}).getDecades().also { it.observeForever { } }
        }
        assertEquals(listOf(1990), live.value)
    }

    @Test
    fun withoutCachedYearsTheCatalogueSyncIsRequestedOnceAndTheRequestsAreTheFallback() {
        val seen = outcomes()
        val syncs = mutableListOf<String>()
        val range = MutableLiveData(YearRange(null, null))
        val live = withClients(firstAlbum = albumAnswer(1974), lastAlbum = albumAnswer(2021)) {
            AlbumRepository({ range }, { syncs += "sync" }).getDecades(seen.sink()).also { it.observeForever { } }
        }
        assertEquals(listOf(1970, 1980, 1990, 2000, 2010, 2020), live.value)
        assertEquals(listOf(false), seen)
        assertEquals(listOf("sync"), syncs)

        // Another emission without years (the catalogue is still empty) starts nothing again.
        range.value = YearRange(null, null)
        assertEquals(listOf("sync"), syncs)
    }

    @Test
    fun theCatalogueReplacesTheFallbackWhenItFills() {
        // Gonic and Ampache: the two requests give one decade (the newest album twice).
        val seen = outcomes()
        val range = MutableLiveData(YearRange(null, null))
        val live = withClients(firstAlbum = albumAnswer(2021), lastAlbum = albumAnswer(2021)) {
            AlbumRepository({ range }, {}).getDecades(seen.sink()).also { it.observeForever { } }
        }
        assertEquals(listOf(2020), live.value)

        range.value = YearRange(1965, 2021)
        assertEquals(listOf(1960, 1970, 1980, 1990, 2000, 2010, 2020), live.value)
        // The fallback had answered, so the catalogue has nothing new to report.
        assertEquals(listOf(false), seen)

        // The catalogue goes on deciding: a newer album extends it, no year at all (a sweep) keeps what is shown.
        range.value = YearRange(1965, 2031)
        assertEquals(listOf(1960, 1970, 1980, 1990, 2000, 2010, 2020, 2030), live.value)
        range.value = YearRange(null, null)
        assertEquals(listOf(1960, 1970, 1980, 1990, 2000, 2010, 2020, 2030), live.value)
    }

    @Test
    fun aCatalogueThatFillsAfterAFailedFallbackReportsNotFailed() {
        failures().forEach { call ->
            val seen = outcomes()
            val range = MutableLiveData(YearRange(null, null))
            val live = withClients(firstAlbum = call, lastAlbum = albumAnswer(2021)) {
                AlbumRepository({ range }, {}).getDecades(seen.sink()).also { it.observeForever { } }
            }
            assertEquals(listOf(true), seen)
            assertNull(live.value)

            range.value = YearRange(1980, 1989)
            assertEquals(listOf(1980), live.value)
            assertEquals(listOf(true, false), seen)
            // And only once.
            range.value = YearRange(1970, 1989)
            assertEquals(listOf(true, false), seen)
        }
    }

    @Test
    fun theFallbackThatAnswersAfterTheCatalogueDoesNotReplaceIt() {
        // The first call is held; the catalogue fills; then the call answers with a single decade.
        val seen = outcomes()
        val range = MutableLiveData(YearRange(null, null))
        val held = mock(Call::class.java) as Call<ApiResponse>
        var callback: retrofit2.Callback<ApiResponse>? = null
        org.mockito.Mockito.doAnswer { callback = it.getArgument(0); null }.whenever(held).enqueue(any())
        val live = withClients(firstAlbum = held, lastAlbum = albumAnswer(2021)) {
            AlbumRepository({ range }, {}).getDecades(seen.sink()).also { it.observeForever { } }
        }
        assertNull(live.value)
        range.value = YearRange(1965, 2021)
        assertEquals(listOf(1960, 1970, 1980, 1990, 2000, 2010, 2020), live.value)
        assertEquals(listOf(false), seen)

        withClients(lastAlbum = albumAnswer(2021)) {
            callback!!.onResponse(held, Response.success(ApiResponse().apply {
                subsonicResponse.status = ResponseStatus.OK
                subsonicResponse.albumList2 = AlbumList2().apply { albums = listOf(album("late", 2021)) }
            }))
        }
        assertEquals(listOf(1960, 1970, 1980, 1990, 2000, 2010, 2020), live.value)
        assertEquals(listOf(false), seen)
    }

    @Test
    fun decadesBetweenTwoYears() {
        assertEquals(listOf(1960, 1970), AlbumRepository.decadesBetween(1969, 1970))
        assertEquals(listOf(2020), AlbumRepository.decadesBetween(2020, 2029))
    }

    // ---- shares

    @Test
    fun sharesEmptyAnswerIsNotFailedAndPostsAnEmptyList() {
        val seen = outcomes()
        val live = withClients(shares = answer { shares = Shares() }) { SharingRepository().getShares(seen.sink()) }
        assertEquals(listOf(false), seen)
        assertEquals(emptyList<Share>(), live.value)
    }

    @Test
    fun sharesDeliverTheList() {
        val seen = outcomes()
        val live = withClients(shares = answer { shares = Shares().apply { shares = listOf(Share(id = "s1")) } }) {
            SharingRepository().getShares(seen.sink())
        }
        assertEquals(listOf(false), seen)
        assertEquals(listOf("s1"), live.value!!.map { it.id })
    }

    @Test
    fun sharesFailuresAreFailedAndPostNothing() {
        failures().forEach { call ->
            val seen = outcomes()
            val live = withClients(shares = call) { SharingRepository().getShares(seen.sink()) }
            assertEquals(listOf(true), seen)
            assertNull(live.value)
        }
    }

    // ---- the old signatures

    @Test
    fun theOldSignaturesStillStartEmptyAndNeedNoListener() {
        withClients(shares = transportFailure()) {
            assertNotNull(SharingRepository().getShares().value)
        }
    }
}
