package com.gesaracino.cithara.ui.settings

import com.gesaracino.cithara.ui.settings.BackgroundPlayback.State
import org.junit.Assert.assertEquals
import org.junit.Test

class BackgroundPlaybackTest {
    @Test
    fun exemptAndNotRestrictedIsAllowed() {
        assertEquals(State.ALLOWED, BackgroundPlayback.state(ignoringOptimizations = true, backgroundRestricted = false))
    }

    @Test
    fun restrictedIsRestrictedWhateverTheOptimizationSays() {
        assertEquals(State.RESTRICTED, BackgroundPlayback.state(ignoringOptimizations = false, backgroundRestricted = true))
        assertEquals(State.RESTRICTED, BackgroundPlayback.state(ignoringOptimizations = true, backgroundRestricted = true))
    }

    @Test
    fun theDefaultIsOptimized() {
        assertEquals(State.OPTIMIZED, BackgroundPlayback.state(ignoringOptimizations = false, backgroundRestricted = false))
    }

    @Test
    fun theRowKeyAndPageMatchTheXml() {
        assertEquals("background_playback", BackgroundPlayback.KEY)
        assertEquals("page_playback", BackgroundPlayback.PAGE_KEY)
    }
}
