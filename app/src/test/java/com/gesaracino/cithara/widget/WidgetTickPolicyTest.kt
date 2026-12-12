package com.gesaracino.cithara.widget

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The widget's clock only runs while someone can see it move. */
class WidgetTickPolicyTest {
    @Test
    fun withNoWidgetNothingTicks() {
        for (playing in listOf(true, false)) {
            for (screenOn in listOf(true, false)) {
                assertFalse(WidgetTickPolicy.shouldTick(playing, hasWidgets = false, screenInteractive = screenOn))
            }
        }
    }

    @Test
    fun aWidgetTicksOnlyWhilePlayingWithTheScreenOn() {
        assertTrue(WidgetTickPolicy.shouldTick(isPlaying = true, hasWidgets = true, screenInteractive = true))
        assertFalse(WidgetTickPolicy.shouldTick(isPlaying = false, hasWidgets = true, screenInteractive = true))
        assertFalse(WidgetTickPolicy.shouldTick(isPlaying = true, hasWidgets = true, screenInteractive = false))
        assertFalse(WidgetTickPolicy.shouldTick(isPlaying = false, hasWidgets = true, screenInteractive = false))
    }

    @Test
    fun theScreenIsWatchedOnlyWhilePlayingWithAWidget() {
        assertTrue(WidgetTickPolicy.shouldWatchScreen(isPlaying = true, hasWidgets = true))
        assertFalse(WidgetTickPolicy.shouldWatchScreen(isPlaying = false, hasWidgets = true))
        assertFalse(WidgetTickPolicy.shouldWatchScreen(isPlaying = true, hasWidgets = false))
        assertFalse(WidgetTickPolicy.shouldWatchScreen(isPlaying = false, hasWidgets = false))
    }
}
