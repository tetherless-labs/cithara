package com.gesaracino.cithara.equalizer

import org.junit.Assert.assertEquals
import org.junit.Test

/** A stored band level is held inside the device's range before it reaches the system equalizer or a slider. */
class EqualizerLevelsTest {
    private val range = shortArrayOf(-1500, 1500)

    @Test
    fun aLevelInsideTheRangeIsUnchanged() {
        assertEquals(0.toShort(), EqualizerLevels.clamp(0, range))
        assertEquals(1500.toShort(), EqualizerLevels.clamp(1500, range))
        assertEquals((-1500).toShort(), EqualizerLevels.clamp(-1500, range))
    }

    @Test
    fun aLevelOutsideTheRangeIsHeldAtTheNearestEdge() {
        assertEquals(1500.toShort(), EqualizerLevels.clamp(32000, range))
        assertEquals((-1500).toShort(), EqualizerLevels.clamp(-32000, range))
        assertEquals(1500.toShort(), EqualizerLevels.clamp(1501, range))
    }

    @Test
    fun withoutAUsableRangeTheLevelIsLeftAlone() {
        assertEquals(32000.toShort(), EqualizerLevels.clamp(32000, null))
        assertEquals(32000.toShort(), EqualizerLevels.clamp(32000, shortArrayOf(5)))
        assertEquals(32000.toShort(), EqualizerLevels.clamp(32000, shortArrayOf(1500, -1500)))
    }
}
