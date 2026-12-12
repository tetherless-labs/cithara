package com.gesaracino.cithara.util

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LyricsRequestMarkTest {

    private val owner = Any()
    private val mark = LyricsRequestMark()

    @Test
    fun nothingIsRequestedAtFirst() {
        assertFalse(mark.isRequested("s1", owner))
    }

    @Test
    fun theSameSongAndOwnerIsRequestedOnce() {
        mark.mark("s1", owner)
        assertTrue(mark.isRequested("s1", owner))
    }

    @Test
    fun anotherSongIsRequestedAgain() {
        mark.mark("s1", owner)
        assertFalse(mark.isRequested("s2", owner))
    }

    @Test
    fun aNewOwnerRequestsAgain() {
        mark.mark("s1", owner)
        assertFalse(mark.isRequested("s1", Any()))
    }

    @Test
    fun clearedLyricsAreRequestedAgain() {
        mark.mark("s1", owner)
        mark.forget()
        assertFalse(mark.isRequested("s1", owner))
    }

    @Test
    fun aMissingSongOrOwnerIsNeverRequested() {
        mark.mark("s1", owner)
        assertFalse(mark.isRequested(null, owner))
        assertFalse(mark.isRequested("s1", null))
    }

    @Test
    fun markingAnotherSongReplacesTheFirst() {
        mark.mark("s1", owner)
        mark.mark("s2", owner)
        assertFalse(mark.isRequested("s1", owner))
        assertTrue(mark.isRequested("s2", owner))
    }
}
