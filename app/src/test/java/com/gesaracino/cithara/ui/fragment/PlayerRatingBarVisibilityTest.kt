package com.gesaracino.cithara.ui.fragment

import com.gesaracino.cithara.util.Constants
import org.junit.Assert.assertEquals
import org.junit.Test

class PlayerRatingBarVisibilityTest {
    @Test fun settingOffNeverShowsTheBar() {
        for (type in listOf(Constants.MEDIA_TYPE_MUSIC, Constants.MEDIA_TYPE_PODCAST, Constants.MEDIA_TYPE_RADIO, null)) {
            assertEquals(type, false, PlayerControllerFragment.ratingBarVisible(false, type))
        }
    }

    @Test fun settingOnShowsTheBarForMusicOnly() {
        assertEquals(true, PlayerControllerFragment.ratingBarVisible(true, Constants.MEDIA_TYPE_MUSIC))
        assertEquals(false, PlayerControllerFragment.ratingBarVisible(true, Constants.MEDIA_TYPE_PODCAST))
        assertEquals(false, PlayerControllerFragment.ratingBarVisible(true, Constants.MEDIA_TYPE_RADIO))
    }

    @Test fun unknownTypeHidesTheBar() {
        assertEquals(false, PlayerControllerFragment.ratingBarVisible(true, null))
    }
}
