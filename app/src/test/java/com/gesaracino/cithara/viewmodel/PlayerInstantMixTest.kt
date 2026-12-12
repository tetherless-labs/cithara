package com.gesaracino.cithara.viewmodel

import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import com.gesaracino.cithara.R
import com.gesaracino.cithara.subsonic.models.Child
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.util.function.BiFunction
import java.util.function.BooleanSupplier
import java.util.function.Consumer

/**
 * What the player's Instant mix chip does with the server's answer (PMX-1). The decision is a pure
 * function of (failed, songs, offline); the tap is tested with a scripted server that ends each
 * request when the test wants, the way the reporting repository call does (the songs are posted,
 * then the outcome is reported, and a failed call posts nothing).
 */
class PlayerInstantMixTest {
    @get:Rule
    val instantTaskExecutorRule = InstantTaskExecutorRule()

    private fun songs(vararg ids: String) = ids.map { Child(it) }

    private fun ids(result: InstantMixResult?): List<String>? = (result as? InstantMixResult.Insert)?.songs?.map { it.id }

    // ---- the decision

    @Test
    fun songsAreInsertedAndTheCountIsTheNumberOfSongs() {
        val result = PlayerInstantMix.decide(failed = false, songs = songs("a", "b", "c"), offline = false)

        assertEquals(listOf("a", "b", "c"), ids(result))
        assertEquals(3, (result as InstantMixResult.Insert).count)
    }

    @Test
    fun oneSongIsOne() {
        assertEquals(1, (PlayerInstantMix.decide(false, songs("a"), false) as InstantMixResult.Insert).count)
    }

    @Test
    fun anAnswerWithNoSongsSaysNoSongs() {
        assertEquals(InstantMixResult.Say(R.string.home_mix_no_songs), PlayerInstantMix.decide(false, emptyList(), false))
    }

    @Test
    fun aFailureWhileOnlineSaysItFailed() {
        assertEquals(InstantMixResult.Say(R.string.home_mix_failed), PlayerInstantMix.decide(true, emptyList(), false))
    }

    @Test
    fun aFailureThatLeftTheAppOfflineSaysOffline() {
        assertEquals(InstantMixResult.Say(R.string.home_mix_offline), PlayerInstantMix.decide(true, emptyList(), true))
    }

    @Test
    fun anAnswerIsNotChangedByBeingOffline() {
        // An answer proves the server is there: the offline flag does not turn songs or "no songs" into "offline".
        assertEquals(listOf("a"), ids(PlayerInstantMix.decide(false, songs("a"), true)))
        assertEquals(InstantMixResult.Say(R.string.home_mix_no_songs), PlayerInstantMix.decide(false, emptyList(), true))
    }

    // ---- the tap

    private class Request(val song: Child, val live: MutableLiveData<List<Child>>, val onOutcome: Consumer<Boolean>) {
        fun answer(vararg ids: String) {
            live.value = ids.map { Child(it) }
            onOutcome.accept(false)
        }

        fun fail() = onOutcome.accept(true)
    }

    private var offline = false
    private val requests = mutableListOf<Request>()

    private val mix = PlayerInstantMix(
        BooleanSupplier { offline },
        BiFunction { song, onOutcome -> MutableLiveData<List<Child>>().also { requests += Request(song, it, onOutcome) } },
    )

    private val track = Child("t1")

    @Test
    fun theRequestIsSentEvenWhenTheAppIsOffline() {
        offline = true

        mix.start(track)

        assertEquals(listOf("t1"), requests.map { it.song.id })
    }

    @Test
    fun theSongsComeBackAsAnInsertAfterTheAnswer() {
        val result = mix.start(track)!!
        assertNull(result.value)

        requests.single().answer("a", "b")

        assertEquals(listOf("a", "b"), ids(result.value))
    }

    @Test
    fun anAnswerWithNoSongsComesBackAsNoSongs() {
        val result = mix.start(track)!!

        requests.single().answer()

        assertEquals(InstantMixResult.Say(R.string.home_mix_no_songs), result.value)
    }

    @Test
    fun aFailureReadsTheOfflineStateAfterTheFailure() {
        val result = mix.start(track)!!
        offline = true // the failure made the app offline: the check runs before the failure is reported

        requests.single().fail()

        assertEquals(InstantMixResult.Say(R.string.home_mix_offline), result.value)
    }

    @Test
    fun aFailureWhileOnlineSaysItFailedAtTheTap() {
        val result = mix.start(track)!!

        requests.single().fail()

        assertEquals(InstantMixResult.Say(R.string.home_mix_failed), result.value)
    }

    @Test
    fun aSecondTapWhileTheMixIsPendingStartsNothing() {
        assertNotNull(mix.start(track))
        assertTrue(mix.isPending)

        assertNull(mix.start(track))
        assertNull(mix.start(Child("t2")))

        assertEquals("no second request", 1, requests.size)
    }

    @Test
    fun theChipWorksAgainAfterTheAnswer() {
        mix.start(track)
        requests.single().answer("a")
        assertFalse(mix.isPending)

        val second = mix.start(track)

        assertNotNull(second)
        assertEquals(2, requests.size)
    }

    @Test
    fun theChipWorksAgainAfterAFailure() {
        mix.start(track)
        requests.single().fail()

        assertNotNull(mix.start(track))
        assertEquals(2, requests.size)
    }

    @Test
    fun aRequestThatEndsBeforeItReturnsIsStillDecided() {
        // A call that fails at once reports before the LiveData is handed back.
        var live: LiveData<List<Child>>? = null
        val instant = PlayerInstantMix(
            BooleanSupplier { false },
            BiFunction { _, onOutcome -> MutableLiveData<List<Child>>().also { live = it; onOutcome.accept(true) } },
        )

        val result = instant.start(track)!!

        assertNotNull(live)
        assertEquals(InstantMixResult.Say(R.string.home_mix_failed), result.value)
        assertFalse(instant.isPending)
    }
}
