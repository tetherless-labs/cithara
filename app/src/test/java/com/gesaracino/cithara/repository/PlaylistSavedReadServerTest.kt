package com.gesaracino.cithara.repository

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The rule behind the saved playlist read of a link: its result is delivered only when the active
 * server is still the one the read started for. The read itself runs on a static executor and the
 * main looper, so the check is tested as the pure helper it uses.
 */
class PlaylistSavedReadServerTest {
    @Test
    fun aReadIsCurrentOnlyWhileTheActiveServerIsUnchanged() {
        assertTrue(PlaylistRepository.savedReadStillCurrent("s1", "s1"))
        assertTrue(PlaylistRepository.savedReadStillCurrent(null, null))
        assertFalse(PlaylistRepository.savedReadStillCurrent("s1", "s2"))
        assertFalse(PlaylistRepository.savedReadStillCurrent("s1", null))
        assertFalse(PlaylistRepository.savedReadStillCurrent(null, "s2"))
    }
}
