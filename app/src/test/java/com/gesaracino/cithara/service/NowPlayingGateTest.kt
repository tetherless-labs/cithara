package com.gesaracino.cithara.service

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NowPlayingGateTest {

    private var now = 1_000L
    private val gate = NowPlayingGate { now }

    @Test
    fun theFirstAnnouncementOfASongIsSent() {
        assertTrue(gate.shouldSend("song-1"))
    }

    @Test
    fun theSameSongWithinThirtySecondsIsNotSentAgain() {
        assertTrue(gate.shouldSend("song-1"))

        now += 29_999L
        assertFalse(gate.shouldSend("song-1"))
    }

    @Test
    fun theSameSongAfterThirtySecondsIsSentAgain() {
        assertTrue(gate.shouldSend("song-1"))

        now += 30_000L
        assertTrue(gate.shouldSend("song-1"))
        // The 30 seconds count from the last send, not from the first one.
        now += 10_000L
        assertFalse(gate.shouldSend("song-1"))
    }

    @Test
    fun anotherSongIsSentAtOnce() {
        assertTrue(gate.shouldSend("song-1"))

        now += 1_000L
        assertTrue(gate.shouldSend("song-2"))
    }

    @Test
    fun afterResetTheSongIsSentAgain() {
        assertTrue(gate.shouldSend("song-1"))

        gate.reset()
        assertTrue(gate.shouldSend("song-1"))
    }
}
