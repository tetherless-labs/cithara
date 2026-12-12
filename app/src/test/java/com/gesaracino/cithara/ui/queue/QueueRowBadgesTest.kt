package com.gesaracino.cithara.ui.queue

import org.junit.Assert.assertEquals
import org.junit.Test

class QueueRowBadgesTest {
    @Test fun settingOffHidesHeartAndStars() {
        for (starred in listOf(true, false)) assertEquals(false, queueRowShowsHeart(false, starred))
        for (rating in listOf(0, 3)) assertEquals(false, queueRowShowsStars(false, rating))
    }

    @Test fun settingOnShowsHeartOnlyWhenStarred() {
        assertEquals(true, queueRowShowsHeart(true, true))
        assertEquals(false, queueRowShowsHeart(true, false))
    }

    @Test fun settingOnShowsStarsOnlyWhenRated() {
        assertEquals(true, queueRowShowsStars(true, 3))
        assertEquals(false, queueRowShowsStars(true, 0))
    }
}
