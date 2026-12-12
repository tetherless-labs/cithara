package com.gesaracino.cithara.library.favorites

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackSongRefreshTest {
    @Test fun oldAnswerCannotOverwriteNewFavoriteOrStarredPass() {
        assertTrue(mayApplyPlaybackSong(1, 1, null, null))
        assertTrue(mayApplyPlaybackSong(1, 1, 5, 5))
        assertFalse(mayApplyPlaybackSong(1, 2, 5, 5))
        assertFalse(mayApplyPlaybackSong(1, 1, 5, 6))
        assertFalse(mayApplyPlaybackSong(1, 1, null, 6))
    }
}
