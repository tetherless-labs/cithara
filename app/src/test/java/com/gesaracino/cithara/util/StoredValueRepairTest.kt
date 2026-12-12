package com.gesaracino.cithara.util

import android.content.SharedPreferences
import com.gesaracino.cithara.testutil.FakeSharedPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/** F-002: a stored Android Auto tab the list no longer offers goes back to the key's default. */
class StoredValueRepairTest {
    private val prefs = FakeSharedPreferences()
    private var writes = 0

    init {
        prefs.registerOnSharedPreferenceChangeListener { _: SharedPreferences, _: String? -> writes++ }
    }

    @Test
    fun anOutOfRangeTabBecomesTheDefaultOfItsKey() {
        prefs.edit().putString("androidauto_first_tab", "15").putString("androidauto_second_tab", "16")
            .putString("androidauto_third_tab", "14").putString("androidauto_fourth_tab", "abc").commit()

        val repaired = StoredValueRepair.repair(prefs)

        assertEquals(
            listOf("androidauto_first_tab", "androidauto_second_tab", "androidauto_third_tab", "androidauto_fourth_tab"),
            repaired,
        )
        assertEquals("0", prefs.getString("androidauto_first_tab", null))
        assertEquals("1", prefs.getString("androidauto_second_tab", null))
        assertEquals("2", prefs.getString("androidauto_third_tab", null))
        assertEquals("3", prefs.getString("androidauto_fourth_tab", null))
    }

    @Test
    fun aValidTabIsLeftAloneAndNothingIsWritten() {
        prefs.edit().putString("androidauto_first_tab", "13").putString("androidauto_second_tab", "-1").commit()
        writes = 0

        assertEquals(emptyList<String>(), StoredValueRepair.repair(prefs))

        assertEquals(0, writes)
        assertEquals("13", prefs.getString("androidauto_first_tab", null))
        assertEquals("-1", prefs.getString("androidauto_second_tab", null))
    }

    @Test
    fun anUnsetKeyIsNotWritten() {
        StoredValueRepair.repair(prefs)

        assertEquals(0, writes)
        assertFalse(prefs.contains("androidauto_first_tab"))
    }

    @Test
    fun aValueOfTheWrongTypeIsReplaced() {
        prefs.edit().putInt("androidauto_first_tab", 15).commit()

        StoredValueRepair.repair(prefs)

        assertEquals("0", prefs.getString("androidauto_first_tab", null))
    }

    @Test
    fun theSecondRunWritesNothing() {
        prefs.edit().putString("androidauto_first_tab", "15").commit()
        StoredValueRepair.repair(prefs)
        writes = 0

        assertEquals(emptyList<String>(), StoredValueRepair.repair(prefs))
        assertEquals(0, writes)
    }

    @Test
    fun anImportedValueIsMappedWithTheSameRules() {
        assertEquals("0", StoredValueRepair.importedValue("androidauto_first_tab", "15"))
        assertEquals("3", StoredValueRepair.importedValue("androidauto_fourth_tab", "16"))
        assertEquals("13", StoredValueRepair.importedValue("androidauto_first_tab", "13"))
        assertEquals("15", StoredValueRepair.importedValue("some_other_key", "15"))
    }

    // F-007: the Turkish and Polish translations stored translated words as the ReplayGain mode.
    @Test
    fun aStoredTranslatedReplayGainModeBecomesTheCanonicalOne() {
        prefs.edit().putString("replay_gain_mode", "parça").commit()
        assertEquals(listOf("replay_gain_mode"), StoredValueRepair.repair(prefs))
        assertEquals("track", prefs.getString("replay_gain_mode", null))

        prefs.edit().putString("replay_gain_mode", "wyłączony").commit()
        StoredValueRepair.repair(prefs)
        assertEquals("disabled", prefs.getString("replay_gain_mode", null))

        prefs.edit().putString("replay_gain_mode", "nonsense").commit()
        StoredValueRepair.repair(prefs)
        assertEquals("disabled", prefs.getString("replay_gain_mode", null))
    }

    @Test
    fun aCanonicalReplayGainModeIsLeftAlone() {
        prefs.edit().putString("replay_gain_mode", "album").commit()
        writes = 0
        assertEquals(emptyList<String>(), StoredValueRepair.repair(prefs))
        assertEquals(0, writes)
    }

    // F-018: "5 minutes" once stored 600, which the player reads as seconds.
    @Test
    fun aStoredPreloadBufferOf600BecomesFiveMinutes() {
        prefs.edit().putString("song_preload_buffer", "600").commit()
        assertEquals(listOf("song_preload_buffer"), StoredValueRepair.repair(prefs))
        assertEquals("300", prefs.getString("song_preload_buffer", null))

        prefs.edit().putString("song_preload_buffer", "7").commit()
        StoredValueRepair.repair(prefs)
        assertEquals("60", prefs.getString("song_preload_buffer", null))

        prefs.edit().putString("song_preload_buffer", "180").commit()
        writes = 0
        assertEquals(emptyList<String>(), StoredValueRepair.repair(prefs))
        assertEquals(0, writes)
    }

    @Test
    fun anImportedPreloadBufferIsMappedWithTheSameRule() {
        assertEquals("300", StoredValueRepair.importedValue("song_preload_buffer", "600"))
        assertEquals("300", StoredValueRepair.importedValue("song_preload_buffer", "300"))
        assertEquals("60", StoredValueRepair.importedValue("song_preload_buffer", "1"))
    }

    @Test
    fun everyKnownTranslatedReplayGainValueMapsWhenImported() {
        val expected = mapOf(
            "kapalı" to "disabled", "parça" to "track", "albüm" to "album", "otomatik" to "auto",
            "wyłączony" to "disabled", "utwór" to "track", "track" to "track", "auto" to "auto", "x" to "disabled",
        )
        for ((stored, canonical) in expected) assertEquals(stored, canonical, StoredValueRepair.importedValue("replay_gain_mode", stored))
    }
}
