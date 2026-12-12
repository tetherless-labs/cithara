package com.gesaracino.cithara.util

import android.os.Handler
import android.os.Looper
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import java.time.Duration

/** The loop behind the mini player's seek bar and the lyrics follow: never two at once, nothing after stop. */
@RunWith(AndroidJUnit4::class)
class RepeatingTickTest {

    private val looper = Looper.getMainLooper()
    private var ticks = 0
    private val tick = RepeatingTick(Handler(looper), 1000) { ticks++ }

    private fun advance(ms: Long) = shadowOf(looper).idleFor(Duration.ofMillis(ms))

    @Test
    fun startedTwiceItStillTicksOncePerPeriod() {
        tick.start()
        tick.start()
        advance(3000)

        assertEquals(3, ticks)
        assertTrue(tick.isRunning)
    }

    @Test
    fun afterStopItNeverTicks() {
        tick.start()
        advance(1000)
        tick.stop()
        advance(5000)

        assertEquals(1, ticks)
        assertFalse(tick.isRunning)
    }

    @Test
    fun itCanStartAgainAfterStop() {
        tick.start()
        advance(1000)
        tick.stop()
        tick.start()
        advance(2000)

        assertEquals(3, ticks)
    }

    @Test
    fun theActionCanStopItselfWithoutAnotherTick() {
        lateinit var self: RepeatingTick
        self = RepeatingTick(Handler(looper), 1000) { ticks++; self.stop() }
        self.start()
        advance(5000)

        assertEquals(1, ticks)
    }
}
