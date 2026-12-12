package com.gesaracino.cithara.viewmodel

import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import androidx.lifecycle.MutableLiveData
import com.gesaracino.cithara.R
import com.gesaracino.cithara.subsonic.models.ArtistID3
import com.gesaracino.cithara.subsonic.models.Child
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import java.util.function.BiConsumer
import java.util.function.BiFunction
import java.util.function.BooleanSupplier
import java.util.function.Consumer
import java.util.function.UnaryOperator

/**
 * What a tap on Best of, Discovery and Made for you does (AOS-12). The server is scripted: a test
 * ends each request when it wants, the way the reporting repository calls do (the songs are posted,
 * then the outcome is reported, and a failed call posts nothing). The saved top songs, the offline
 * state and the rating filter are fakes.
 */
class HomeMixesTest {
    @get:Rule
    val instantTaskExecutorRule = InstantTaskExecutorRule()

    private class Request<T>(val argument: T, val live: MutableLiveData<List<Child>>, val onOutcome: Consumer<Boolean>) {
        fun answer(vararg ids: String) {
            live.value = ids.map { Child(it) }
            onOutcome.accept(false)
        }

        /** No usable answer: nothing is posted. */
        fun fail() = onOutcome.accept(true)
    }

    private var offline = false
    private val mixRequests = mutableListOf<Request<Child>>()
    private val topSongRequests = mutableListOf<Request<ArtistID3>>()

    // The top songs the artist page saved, by artist id.
    private val saved = mutableMapOf<String, List<Child>?>()
    private val savedReads = mutableListOf<String>()
    private var holdSavedReads = false
    private val heldReads = mutableListOf<() -> Unit>()

    // Ids the rating filter drops, and how many times it ran.
    private var ratedOut = emptySet<String>()
    private var filterRuns = 0

    private val mixes = HomeMixes(
        BooleanSupplier { offline },
        BiFunction { track, onOutcome -> MutableLiveData<List<Child>>().also { mixRequests += Request(track, it, onOutcome) } },
        BiFunction { artist, onOutcome -> MutableLiveData<List<Child>>().also { topSongRequests += Request(artist, it, onOutcome) } },
        BiConsumer { id, callback ->
            savedReads += id
            val deliver = { callback.accept(saved[id]) }
            if (holdSavedReads) heldReads += deliver else deliver()
        },
        UnaryOperator { songs -> filterRuns++; songs.filter { it.id !in ratedOut } },
    )

    private val artist = ArtistID3(id = "r1", name = "Artist")
    private val track = Child("t1")

    private fun songs(vararg ids: String) = ids.map { Child(it) }

    private fun ids(result: MixStart?): List<String>? = (result as? MixStart.Play)?.songs?.map { it.id }

    private fun say(result: MixStart?): Int? = (result as? MixStart.Say)?.message

    // ---- Best of, offline

    @Test
    fun offlineBestOfPlaysTheFirstTenSavedTopSongsWithNoRequest() {
        offline = true
        saved["r1"] = (1..12).map { Child("s$it") }

        val result = mixes.startBestOf(artist).value

        assertEquals((1..10).map { "s$it" }, ids(result))
        assertEquals(emptyList<Any>(), topSongRequests)
        assertEquals(listOf("r1"), savedReads)
    }

    @Test
    fun offlineBestOfWithoutSavedTopSongsSaysTheOfflineSentence() {
        offline = true

        assertEquals(R.string.home_mix_offline, say(mixes.startBestOf(artist).value))
        // An artist page that was answered with no top songs saved an empty list: still nothing to play.
        saved["r1"] = emptyList()
        assertEquals(R.string.home_mix_offline, say(mixes.startBestOf(artist).value))
        assertEquals(emptyList<Any>(), topSongRequests)
    }

    @Test
    fun anArtistWithoutAnIdHasNoSavedCopy() {
        offline = true

        assertEquals(R.string.home_mix_offline, say(mixes.startBestOf(ArtistID3(name = "No id")).value))
        assertEquals(emptyList<String>(), savedReads)
    }

    // ---- Best of, online

    @Test
    fun onlineBestOfPlaysTheServersAnswerAndReadsNothingSaved() {
        saved["r1"] = songs("old")

        val live = mixes.startBestOf(artist)
        assertNull("nothing is decided before the server answers", live.value)
        topSongRequests.single().answer("a", "b")

        assertEquals(listOf("a", "b"), ids(live.value))
        assertEquals(emptyList<String>(), savedReads)
    }

    @Test
    fun onlineBestOfPlaysTheSavedTopSongsWhenTheCallFails() {
        saved["r1"] = (1..12).map { Child("s$it") }

        val live = mixes.startBestOf(artist)
        topSongRequests.single().fail()

        assertEquals((1..10).map { "s$it" }, ids(live.value))
    }

    @Test
    fun onlineBestOfPlaysTheSavedTopSongsWhenTheAnswerIsEmptyOrTheServerHasNoSuchOperation() {
        // A server without top songs ("not supported") answers with no songs, which the repository reports as an empty answer.
        saved["r1"] = songs("s1", "s2")

        val live = mixes.startBestOf(artist)
        topSongRequests.single().answer()

        assertEquals(listOf("s1", "s2"), ids(live.value))
    }

    @Test
    fun onlineBestOfWithAFailureAndNothingSavedSaysTheFailureSentence() {
        val live = mixes.startBestOf(artist)
        topSongRequests.single().fail()

        assertEquals(R.string.home_best_of_failed, say(live.value))
    }

    @Test
    fun aFailureThatMadeTheAppOfflineSaysTheOfflineSentence() {
        val live = mixes.startBestOf(artist)
        offline = true // the reachability check records "server gone" before the failure is reported
        topSongRequests.single().fail()

        assertEquals(R.string.home_mix_offline, say(live.value))
    }

    @Test
    fun onlineBestOfWithAnEmptyAnswerAndNothingSavedSaysThereAreNoSongs() {
        saved["r1"] = emptyList()

        val live = mixes.startBestOf(artist)
        topSongRequests.single().answer()

        assertEquals(R.string.home_best_of_no_songs, say(live.value))
    }

    @Test
    fun theRequestAsksForTenAndKeepsTheArtist() {
        mixes.startBestOf(artist)

        assertEquals("r1", topSongRequests.single().argument.id)
        assertEquals(10, HomeMixes.SAVED_COUNT)
    }

    // ---- Best of, the rating filter

    @Test
    fun theRatingFilterAppliesToTheServersSongs() {
        ratedOut = setOf("b")

        val live = mixes.startBestOf(artist)
        topSongRequests.single().answer("a", "b", "c")

        assertEquals(listOf("a", "c"), ids(live.value))
    }

    @Test
    fun theRatingFilterAppliesToTheSavedSongsAfterTakingTheFirstTen() {
        offline = true
        ratedOut = setOf("s1", "s11")
        saved["r1"] = (1..12).map { Child("s$it") }

        // The first ten, then the filter, as the server's ten are filtered: s11 was never among them.
        assertEquals((2..10).map { "s$it" }, ids(mixes.startBestOf(artist).value))
    }

    @Test
    fun songsThatTheRatingFilterRemovesAllFallBackToTheSavedCopyThenToTheNoSongsSentence() {
        ratedOut = setOf("a")
        saved["r1"] = songs("s1")

        val live = mixes.startBestOf(artist)
        topSongRequests.single().answer("a")
        assertEquals(listOf("s1"), ids(live.value))

        saved.clear()
        val none = mixes.startBestOf(artist)
        topSongRequests.last().answer("a")
        assertEquals(R.string.home_best_of_no_songs, say(none.value))
    }

    @Test
    fun savedSongsThatTheRatingFilterRemovesAllSayTheOfflineSentence() {
        offline = true
        ratedOut = setOf("s1")
        saved["r1"] = songs("s1")

        assertEquals(R.string.home_mix_offline, say(mixes.startBestOf(artist).value))
    }

    // ---- Discovery and Made for you

    @Test
    fun offlineAMixSaysTheOfflineSentenceAtOnceWithNoRequest() {
        offline = true

        val live = mixes.startMix(track)

        assertEquals("decided at the tap", R.string.home_mix_offline, say(live.value))
        assertEquals(emptyList<Any>(), mixRequests)
    }

    @Test
    fun aMixThatFailsSaysTheFailureSentence() {
        val live = mixes.startMix(track)
        assertNull(live.value)
        mixRequests.single().fail()

        assertEquals(R.string.home_mix_failed, say(live.value))
    }

    @Test
    fun aMixThatFailsBecauseTheServerIsGoneSaysTheOfflineSentence() {
        val live = mixes.startMix(track)
        offline = true
        mixRequests.single().fail()

        assertEquals(R.string.home_mix_offline, say(live.value))
    }

    @Test
    fun aMixWithNoSongsSaysSo() {
        val live = mixes.startMix(track)
        mixRequests.single().answer()

        assertEquals(R.string.home_mix_no_songs, say(live.value))
    }

    @Test
    fun aMixWithSongsPlaysThemAsTheyAreWithoutTheRatingFilter() {
        ratedOut = setOf("m2")

        val live = mixes.startMix(track)
        assertEquals("t1", mixRequests.single().argument.id)
        mixRequests.single().answer("t1", "m2", "m3")

        assertEquals(listOf("t1", "m2", "m3"), ids(live.value))
        assertEquals("the instant mix was never filtered", 0, filterRuns)
    }

    // ---- The newest tap wins

    @Test
    fun aMixThatAnswersAfterANewerTapNeverStartsAndSaysNothing() {
        val first = mixes.startMix(track)
        val second = mixes.startMix(Child("t2"))

        // The first one answers late, after the second tap: it is dropped.
        mixRequests[0].answer("a", "b")
        assertNull(first.value)

        mixRequests[1].answer("c")
        assertEquals(listOf("c"), ids(second.value))
        assertNull("still nothing for the first", first.value)
    }

    @Test
    fun aMixThatFailsAfterANewerTapSaysNothing() {
        val first = mixes.startMix(track)
        val second = mixes.startMix(Child("t2"))

        mixRequests[0].fail()
        mixRequests[1].answer("c")

        assertNull(first.value)
        assertEquals(listOf("c"), ids(second.value))
    }

    @Test
    fun theNewestTapIsTheNewestWhateverTheSection() {
        val mix = mixes.startMix(track)
        val bestOf = mixes.startBestOf(artist)

        mixRequests.single().answer("a")
        assertNull("a Best of tap came after the mix tap", mix.value)

        topSongRequests.single().answer("b")
        assertEquals(listOf("b"), ids(bestOf.value))
    }

    @Test
    fun aBestOfThatAnswersAfterANewerBestOfTapNeverStarts() {
        val first = mixes.startBestOf(artist)
        val second = mixes.startBestOf(ArtistID3(id = "r2", name = "Other"))

        topSongRequests[0].answer("a")
        assertNull(first.value)
        topSongRequests[1].answer("b")
        assertEquals(listOf("b"), ids(second.value))
    }

    @Test
    fun aSavedCopyThatIsReadAfterANewerTapIsDropped() {
        offline = true
        saved["r1"] = songs("s1")
        holdSavedReads = true

        val first = mixes.startBestOf(artist)
        val second = mixes.startMix(track) // offline: decided at once

        heldReads.forEach { it() }

        assertNull("the copy of the first tap arrived after the second tap", first.value)
        assertEquals(R.string.home_mix_offline, say(second.value))
    }

    @Test
    fun aTapAfterTheFirstOneHasEndedIsDecidedOnItsOwn() {
        val first = mixes.startMix(track)
        mixRequests.single().answer("a")
        assertEquals(listOf("a"), ids(first.value))

        val second = mixes.startMix(track)
        mixRequests.last().fail()
        assertEquals(R.string.home_mix_failed, say(second.value))
        assertEquals("the first result is left as it was", listOf("a"), ids(first.value))
    }
}
