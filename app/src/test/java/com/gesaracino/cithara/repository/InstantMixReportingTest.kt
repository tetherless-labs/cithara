package com.gesaracino.cithara.repository

import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import com.gesaracino.cithara.App
import com.gesaracino.cithara.library.remote.FakeCall
import com.gesaracino.cithara.subsonic.Subsonic
import com.gesaracino.cithara.subsonic.api.browsing.BrowsingClient
import com.gesaracino.cithara.subsonic.base.ApiResponse
import com.gesaracino.cithara.subsonic.models.AlbumWithSongsID3
import com.gesaracino.cithara.subsonic.models.Child
import com.gesaracino.cithara.subsonic.models.Error
import com.gesaracino.cithara.subsonic.models.ResponseStatus
import com.gesaracino.cithara.subsonic.models.SimilarSongs
import com.gesaracino.cithara.subsonic.models.SimilarSongs2
import com.gesaracino.cithara.subsonic.models.SubsonicResponse
import com.gesaracino.cithara.util.Constants.SeedType
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.mockStatic
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.kotlin.any
import org.mockito.kotlin.whenever
import retrofit2.Call
import retrofit2.Response
import java.io.IOException
import java.util.function.Consumer

/**
 * The instant mix of Home's Discovery and Made for you (AOS-12): the reporting variant
 * [SongRepository.getInstantMixReporting] tells a failure from songs from an answer with none, which
 * the old [SongRepository.getInstantMix] cannot (it posts nothing in all three cases and so leaves a
 * tap that does nothing). The old signature is checked to be as it was. The retrofit client is
 * mocked behind `App` (static mock), and [FakeCall] answers synchronously.
 */
class InstantMixReportingTest {
    @get:Rule
    val instantTaskExecutorRule = InstantTaskExecutorRule()

    private fun answer(status: String = ResponseStatus.OK, fill: SubsonicResponse.() -> Unit = {}): Call<ApiResponse> =
        FakeCall(Response.success(ApiResponse().apply { subsonicResponse.status = status; subsonicResponse.fill() }))

    private fun httpError(): Call<ApiResponse> =
        FakeCall(Response.error(500, "".toResponseBody("application/json".toMediaType())))

    private fun transportFailure(): Call<ApiResponse> = FakeCall(failure = IOException("offline"))

    /** The three ways a call fails. */
    private fun failures() = listOf(httpError(), answer(ResponseStatus.FAILED), transportFailure())

    private fun theSong(id: String) = answer { song = Child(id) }

    private fun similar(vararg ids: String) = answer { similarSongs = SimilarSongs().apply { songs = ids.map { Child(it) } } }

    private fun similar2(vararg ids: String) = answer { similarSongs2 = SimilarSongs2().apply { songs = ids.map { Child(it) } } }

    private fun album(vararg ids: String) = answer { album = AlbumWithSongsID3(ids.map { Child(it) }) }

    private fun ids(list: List<Child>?) = list?.map { it.id }

    /** What a test scripted for each request, and which ones were sent. */
    private class Browsing(
        val song: Call<ApiResponse>? = null,
        val similar: Call<ApiResponse>? = null,
        val similar2: Call<ApiResponse>? = null,
        val album: Call<ApiResponse>? = null,
    ) {
        val client: BrowsingClient = mock(BrowsingClient::class.java).also { browsing ->
            song?.let { whenever(browsing.getSong(any())).thenReturn(it) }
            similar?.let { whenever(browsing.getSimilarSongs(any(), any())).thenReturn(it) }
            similar2?.let { whenever(browsing.getSimilarSongs2(any(), any())).thenReturn(it) }
            album?.let { whenever(browsing.getAlbum(any())).thenReturn(it) }
        }
    }

    private fun <T> serving(browsing: Browsing, block: () -> T): T {
        val subsonic = mock(Subsonic::class.java)
        whenever(subsonic.browsingClient).thenReturn(browsing.client)
        mockStatic(App::class.java).use { app ->
            app.`when`<Subsonic> { App.getSubsonicClientInstance(false) }.thenReturn(subsonic)
            return block()
        }
    }

    private fun reporting(browsing: Browsing, type: SeedType = SeedType.TRACK, count: Int = 20): Pair<List<Boolean>, List<String>?> {
        val seen = mutableListOf<Boolean>()
        var mix: androidx.lifecycle.LiveData<List<Child>>? = null
        serving(browsing) { mix = SongRepository().getInstantMixReporting("seed", type, count, Consumer { seen += it }) }
        return seen to ids(mix!!.value)
    }

    // ---- a track: the song, then the similar ones

    @Test
    fun aTrackWithSimilarSongsPostsTheMixAndIsNotFailed() {
        val (seen, mix) = reporting(Browsing(song = theSong("seed"), similar = similar("a", "b", "c")))

        assertEquals(listOf("seed", "a", "b", "c"), mix)
        assertEquals(listOf(false), seen)
    }

    @Test
    fun aShortMixIsPostedWholeNotFailed() {
        // Partial songs: fewer than the count, but the server answered everything it was asked.
        val (seen, mix) = reporting(Browsing(song = theSong("seed"), similar = similar("a")))

        assertEquals(listOf("seed", "a"), mix)
        assertEquals(listOf(false), seen)
    }

    @Test
    fun theSeedIsNotRepeatedWhenTheSimilarSongsHoldIt() {
        val (_, mix) = reporting(Browsing(song = theSong("seed"), similar = similar("seed", "a")))

        assertEquals(listOf("seed", "a"), mix)
    }

    @Test
    fun noSimilarSongsLeavesTheSeedAloneNotFailed() {
        val (seen, mix) = reporting(Browsing(song = theSong("seed"), similar = similar()))

        assertEquals(listOf("seed"), mix)
        assertEquals(listOf(false), seen)
    }

    @Test
    fun aServerWithoutSimilarSongsAnsweredWithNoneNotAFailure() {
        val notSupported = listOf(
            FakeCall(Response.error(501, "Not Implemented".toResponseBody("text/plain".toMediaType()))),
            FakeCall(Response.error(404, "404 page not found".toResponseBody("text/plain".toMediaType()))),
        )
        for (call in notSupported) {
            val (seen, mix) = reporting(Browsing(song = theSong("seed"), similar = call))

            assertEquals(listOf("seed"), mix)
            assertEquals(listOf(false), seen)
        }
    }

    private fun errorAnswer(code: Int) = answer(ResponseStatus.FAILED) { error = Error().apply { this.code = code } }

    private fun httpAnswer(status: Int): Call<ApiResponse> =
        FakeCall(Response.error(status, "".toResponseBody("text/plain".toMediaType())))

    /** Error 0, error 70 and a gone route only say there are none to give: the seed still plays. */
    @Test
    fun anErrorThatOnlySaysThereAreNoSimilarSongsStillPlaysTheSeed() {
        for (call in listOf(errorAnswer(0), errorAnswer(70), httpAnswer(410))) {
            val (seen, mix) = reporting(Browsing(song = theSong("seed"), similar = call))

            assertEquals(listOf("seed"), mix)
            assertEquals(listOf(false), seen)
        }
    }

    @Test
    fun aServerFaultOrARefusedSignInOnTheSimilarSongsRequestIsAFailure() {
        for (call in listOf(httpAnswer(500), httpAnswer(503), errorAnswer(40), errorAnswer(50))) {
            val (seen, mix) = reporting(Browsing(song = theSong("seed"), similar = call))

            assertNull(mix)
            assertEquals(listOf(true), seen)
        }
    }

    /** Only the similar-songs request may answer "none" with an error: the seed itself has to be read. */
    @Test
    fun aMissingRouteOrErrorZeroOnTheSeedRequestIsAFailure() {
        for (call in listOf(httpAnswer(404), httpAnswer(501), errorAnswer(0), errorAnswer(70))) {
            val (seen, mix) = reporting(Browsing(song = call, similar = similar("a")))

            assertNull(mix)
            assertEquals(listOf(true), seen)
        }
    }

    @Test
    fun aFailedSongRequestPostsNothingAndIsFailed() {
        failures().forEach { call ->
            val browsing = Browsing(song = call, similar = similar("a"))
            val (seen, mix) = reporting(browsing)

            assertNull("nothing is posted", mix)
            assertEquals(listOf(true), seen)
            verify(browsing.client, never()).getSimilarSongs(any(), any())
        }
    }

    @Test
    fun aFailedSimilarSongsRequestPostsNothingAndIsFailed() {
        failures().forEach { call ->
            val (seen, mix) = reporting(Browsing(song = theSong("seed"), similar = call))

            assertNull("the seed alone is not played as if it were the mix", mix)
            assertEquals(listOf(true), seen)
        }
    }

    @Test
    fun aSongTheServerDoesNotKnowIsAnAnswerWithNoSongsAndAsksForNoSimilarOnes() {
        val browsing = Browsing(song = answer(), similar = similar("a"))
        val (seen, mix) = reporting(browsing)

        assertEquals(emptyList<String>(), mix)
        assertEquals(listOf(false), seen)
        verify(browsing.client, never()).getSimilarSongs(any(), any())
    }

    @Test
    fun theOutcomeIsReportedOnceAndIsOptional() {
        val seen = mutableListOf<Boolean>()
        serving(Browsing(song = theSong("seed"), similar = similar("a"))) {
            SongRepository().getInstantMixReporting("seed", SeedType.TRACK, 20, Consumer { seen += it })
        }
        assertEquals(listOf(false), seen)

        val live = serving(Browsing(song = theSong("seed"), similar = similar("a"))) {
            SongRepository().getInstantMixReporting("seed", SeedType.TRACK, 20, null)
        }
        assertEquals(listOf("seed", "a"), ids(live.value))
    }

    @Test
    fun theMixHasNoValueUntilItEnds() {
        val held = mock(Call::class.java) as Call<ApiResponse>
        val live = serving(Browsing(song = held)) { SongRepository().getInstantMixReporting("seed", SeedType.TRACK, 20, null) }

        assertNull(live.value)
    }

    // ---- the other seeds

    @Test
    fun anArtistSeedWithEnoughSimilarSongsAsksNoFallback() {
        val browsing = Browsing(similar2 = similar2("a", "b", "c", "d"), similar = similar("x"))
        val (seen, mix) = reporting(browsing, SeedType.ARTIST, count = 6)

        assertEquals(listOf("a", "b", "c", "d"), mix)
        assertEquals(listOf(false), seen)
        verify(browsing.client, never()).getSimilarSongs(any(), any())
    }

    @Test
    fun anArtistSeedWithTooFewSongsAddsTheSimilarOnes() {
        val (seen, mix) = reporting(Browsing(similar2 = similar2("a"), similar = similar("b", "a")), SeedType.ARTIST, count = 6)

        assertEquals(listOf("a", "b"), mix)
        assertEquals(listOf(false), seen)
    }

    @Test
    fun anArtistSeedWithNoSimilarArtistsIsAnEmptyAnswer() {
        val (seen, mix) = reporting(Browsing(similar2 = similar2()), SeedType.ARTIST)

        assertEquals(emptyList<String>(), mix)
        assertEquals(listOf(false), seen)
    }

    @Test
    fun anAlbumSeedGivesItsFirstSongsUpToTheCount() {
        val (seen, mix) = reporting(Browsing(album = album("a", "b", "c", "d", "e")), SeedType.ALBUM, count = 4)

        assertEquals(listOf("a", "b", "c", "d"), mix)
        assertEquals(listOf(false), seen)
    }

    @Test
    fun aFailedAlbumRequestIsFailed() {
        failures().forEach { call ->
            val (seen, mix) = reporting(Browsing(album = call), SeedType.ALBUM)

            assertNull(mix)
            assertEquals(listOf(true), seen)
        }
    }

    // ---- the sheets and the artist page (OUX-1.07): the album and artist wrappers report as the song one does

    private fun fromAlbumSheet(browsing: Browsing): Pair<List<Boolean>, List<String>?> {
        val seen = mutableListOf<Boolean>()
        var mix: androidx.lifecycle.LiveData<List<Child>>? = null
        serving(browsing) {
            mix = AlbumRepository().getInstantMixReporting(com.gesaracino.cithara.subsonic.models.AlbumID3(id = "al1"), 4, Consumer { seen += it })
        }
        return seen to ids(mix!!.value)
    }

    private fun fromArtistSheet(browsing: Browsing): Pair<List<Boolean>, List<String>?> {
        val seen = mutableListOf<Boolean>()
        var mix: androidx.lifecycle.LiveData<List<Child>>? = null
        serving(browsing) {
            mix = ArtistRepository().getInstantMixReporting(com.gesaracino.cithara.subsonic.models.ArtistID3(id = "ar1"), 6, Consumer { seen += it })
        }
        return seen to ids(mix!!.value)
    }

    @Test
    fun theAlbumSheetGetsTheMixOrAFailureNeverNothing() {
        val (seen, mix) = fromAlbumSheet(Browsing(album = album("a", "b", "c", "d", "e")))
        assertEquals(listOf("a", "b", "c", "d"), mix)
        assertEquals(listOf(false), seen)

        failures().forEach { call ->
            val (failedSeen, failedMix) = fromAlbumSheet(Browsing(album = call))
            assertNull(failedMix)
            assertEquals(listOf(true), failedSeen)
        }
    }

    @Test
    fun theArtistSheetAndPageGetTheMixOrAFailureNeverNothing() {
        val (seen, mix) = fromArtistSheet(Browsing(similar2 = similar2("a", "b", "c", "d")))
        assertEquals(listOf("a", "b", "c", "d"), mix)
        assertEquals(listOf(false), seen)

        failures().forEach { call ->
            val (failedSeen, failedMix) = fromArtistSheet(Browsing(similar2 = call))
            assertNull(failedMix)
            assertEquals(listOf(true), failedSeen)
        }
    }

    // ---- the old signature is as it was

    private fun plain(browsing: Browsing, type: SeedType = SeedType.TRACK) =
        serving(browsing) { SongRepository().getInstantMix("seed", type, 20) }

    @Test
    fun theOldSignatureStartsWithAnEmptyListAndPostsTheMixIncrementally() {
        val live = plain(Browsing(song = theSong("seed"), similar = similar("a", "b")))

        assertEquals(listOf("seed", "a", "b"), ids(live.value))
    }

    @Test
    fun theOldSignatureGivesNoSignalWhenItFailsOrFindsNothing() {
        // The list it started with, empty: a caller cannot tell a failure from an answer with no songs.
        failures().forEach { call ->
            assertEquals(emptyList<String>(), ids(plain(Browsing(song = call)).value))
        }
        assertEquals(emptyList<String>(), ids(plain(Browsing(song = answer())).value))
    }
}
