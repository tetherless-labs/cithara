package com.gesaracino.cithara.viewmodel

import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.util.function.Consumer

/**
 * OUX-2.07: when the player asks for lyrics and what the lyrics pane says. The gate is the app's
 * offline state (a LAN-only Wi-Fi that is not "validated" is online), the song is marked as asked
 * only after an answer, a failure is not "no lyrics", and a reconnect asks again once.
 */
class PlayerLyricsStateTest {
    @get:Rule
    val instantTaskExecutorRule = InstantTaskExecutorRule()

    private var offline = false
    private val owner = Any()
    private val sent = mutableListOf<String>()
    private val answers = mutableListOf<Consumer<LyricsAnswer>>()

    private fun requests(reconnectsAtStart: Long = 0) = PlayerLyricsRequests(
        { offline },
        { songId, _, answered -> sent += songId; answers += answered },
        reconnectsAtStart,
    )

    @Test
    fun onlineAppAsksEvenWhenTheDeviceNetworkIsNotValidated() {
        // The gate reads only the app's offline state: nothing here knows about NET_CAPABILITY_VALIDATED.
        val r = requests()
        offline = false

        assertTrue(r.start("s1", owner, hasSaved = false))
        assertEquals(listOf("s1"), sent)
    }

    @Test
    fun offlineWithNothingSavedSendsNothingAndSaysSo() {
        val r = requests()
        offline = true

        assertFalse(r.start("s1", owner, hasSaved = false))
        assertTrue(sent.isEmpty())
        assertEquals(LyricsState.OFFLINE_NOT_SAVED, r.state.value)
    }

    @Test
    fun offlineWithSavedLyricsKeepsThemOnShow() {
        val r = requests()
        offline = true

        r.start("s1", owner, hasSaved = true)

        assertEquals(LyricsState.LOADED, r.state.value)
    }

    @Test
    fun theSongIsMarkedOnlyAfterAnAnswer() {
        val r = requests()

        r.start("s1", owner, hasSaved = false)
        // In flight: the same song and screen are not asked again, but nothing is marked as answered yet.
        assertTrue(r.isCovered("s1", owner))
        assertEquals(LyricsState.PENDING, r.state.value)
        r.cancel()
        assertFalse(r.isCovered("s1", owner))

        r.start("s1", owner, hasSaved = false)
        answers.last().accept(LyricsAnswer.FOUND)
        assertTrue(r.isCovered("s1", owner))
        assertEquals(LyricsState.LOADED, r.state.value)
    }

    @Test
    fun anOfflineAttemptIsNotMarked() {
        val r = requests()
        offline = true

        r.start("s1", owner, hasSaved = false)

        assertFalse(r.isCovered("s1", owner))
    }

    @Test
    fun aFailureIsNotNoLyricsAndAnEmptyAnswerIs() {
        val r = requests()

        r.start("s1", owner, hasSaved = false)
        answers.last().accept(LyricsAnswer.FAILED)
        assertEquals(LyricsState.FAILED, r.state.value)

        r.cancel()
        r.start("s2", owner, hasSaved = false)
        answers.last().accept(LyricsAnswer.EMPTY)
        assertEquals(LyricsState.EMPTY, r.state.value)
    }

    @Test
    fun aReconnectAfterAFailureAsksOnce() {
        val r = requests(reconnectsAtStart = 3)
        r.start("s1", owner, hasSaved = false)
        answers.last().accept(LyricsAnswer.FAILED)

        assertTrue(r.onReconnects(4))
        assertFalse(r.onReconnects(4))
        assertFalse(r.onReconnects(5))
        // The caller's next start sends again: the mark was forgotten.
        assertFalse(r.isCovered("s1", owner))
        assertTrue(r.start("s1", owner, hasSaved = false))
        assertEquals(listOf("s1", "s1"), sent)
    }

    @Test
    fun theSameSongReloadedDuringTheRetryDoesNotAskASecondTime() {
        // A reconnect also reloads the song: its reload must neither cancel the retry in flight
        // (setLiveMedia asks isSongCovered) nor start another request (the refresh asks isCovered).
        val r = requests(reconnectsAtStart = 0)
        r.start("s1", owner, hasSaved = false)
        answers.last().accept(LyricsAnswer.FAILED)

        assertTrue(r.onReconnects(1))
        assertTrue(r.start("s1", owner, hasSaved = false)) // the retry, in flight
        assertTrue(r.isSongCovered("s1"))
        assertTrue(r.isCovered("s1", owner))
        assertFalse(r.isSongCovered("s2"))

        answers.last().accept(LyricsAnswer.FOUND)
        assertTrue(r.isSongCovered("s1"))
        assertEquals(listOf("s1", "s1"), sent) // the first attempt and one retry
    }

    @Test
    fun aReconnectAfterOfflineWithNothingSavedAsks() {
        val r = requests()
        offline = true
        r.start("s1", owner, hasSaved = false)

        offline = false
        assertTrue(r.onReconnects(1))
    }

    @Test
    fun aReconnectAsksNothingWhenTheLastAttemptWorked() {
        val r = requests()
        r.start("s1", owner, hasSaved = false)
        answers.last().accept(LyricsAnswer.FOUND)

        assertFalse(r.onReconnects(1))
    }

    @Test
    fun theAnswerOfAReplacedRequestIsIgnored() {
        val r = requests()
        r.start("s1", owner, hasSaved = false)
        val old = answers.last()
        r.cancel()
        r.start("s2", owner, hasSaved = false)

        old.accept(LyricsAnswer.FAILED)

        assertEquals(LyricsState.PENDING, r.state.value)
        assertFalse(r.onReconnects(1))
    }

    @Test
    fun anEmptyFallbackAfterAFailedExtensionRequestIsAFailureNotNoLyrics() {
        // COR-04: getLyricsBySongId failed, getLyrics answered ok and empty.
        assertEquals(LyricsAnswer.FAILED, LyricsAnswer.whenFallbackHasNone(primaryFailed = true))
        val r = requests()
        r.start("s1", owner, hasSaved = false)
        answers.last().accept(LyricsAnswer.whenFallbackHasNone(primaryFailed = true))
        assertEquals(LyricsState.FAILED, r.state.value)
    }

    @Test
    fun anEmptyFallbackAfterAnEmptyExtensionAnswerIsNoLyrics() {
        assertEquals(LyricsAnswer.EMPTY, LyricsAnswer.whenFallbackHasNone(primaryFailed = false))
        val r = requests()
        r.start("s1", owner, hasSaved = false)
        answers.last().accept(LyricsAnswer.whenFallbackHasNone(primaryFailed = false))
        assertEquals(LyricsState.EMPTY, r.state.value)
    }
}
