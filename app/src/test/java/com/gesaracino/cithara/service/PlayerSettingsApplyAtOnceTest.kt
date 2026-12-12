package com.gesaracino.cithara.service

import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.App
import com.gesaracino.cithara.util.ReplayGainUtil
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import java.io.File
import kotlin.math.pow

/**
 * REM-023 (F-024 e and f, F-041, F-042): the player buttons and the gain follow their settings at once.
 * The keys the service reacts to are compared with global_preferences.xml, the service is checked to
 * register the listeners, and "disabled" is checked to take the gain of the playing song off.
 */
@RunWith(AndroidJUnit4::class)
class PlayerSettingsApplyAtOnceTest {
    private val prefs get() = App.getInstance().preferences
    private val root: File = listOf(".", "app").map { File(it) }.first { File(it, "src/main/java").isDirectory }

    @Before
    fun nothingStored() {
        prefs.edit().clear().commit()
        ReplayGainUtil.getAudioProcessor().setGainImmediate(0f)
    }

    private fun xmlKeys(): Set<String> =
        Regex("""(?:android|app):key="([^"]+)"""")
            .findAll(File(root, "src/main/res/xml/global_preferences.xml").readText())
            .map { it.groupValues[1] }.toSet()

    @Test
    fun theKeysAreRealSettings() {
        val keys = xmlKeys()
        for (key in listOf(
            "custom_command_first_button", "custom_command_second_button",
            "replay_gain_mode", "replay_gain_prevent_clipping", "loudness_preamp"
        )) {
            assertTrue("$key is not a key of global_preferences.xml", key in keys)
        }
    }

    @Test
    fun onlyTheTwoButtonKeysRebuildTheLayout() {
        assertTrue(PlayerSettingKeys.rebuildsPlayerButtons("custom_command_first_button"))
        assertTrue(PlayerSettingKeys.rebuildsPlayerButtons("custom_command_second_button"))
        assertFalse(PlayerSettingKeys.rebuildsPlayerButtons("replay_gain_mode"))
        assertFalse(PlayerSettingKeys.rebuildsPlayerButtons(null))
    }

    @Test
    fun onlyTheThreeGainKeysChangeTheGain() {
        assertTrue(PlayerSettingKeys.changesGain("replay_gain_mode"))
        assertTrue(PlayerSettingKeys.changesGain("replay_gain_prevent_clipping"))
        assertTrue(PlayerSettingKeys.changesGain("loudness_preamp"))
        assertFalse(PlayerSettingKeys.changesGain("custom_command_first_button"))
        assertFalse(PlayerSettingKeys.changesGain(null))
    }

    @Test
    fun theServiceRegistersAndUnregistersEveryPreferenceListener() {
        val source = File(root, "src/main/java/com/gesaracino/cithara/service/BaseMediaService.kt").readText()
        for (name in listOf("upnpSwitchListener", "skipSilenceListener", "playerButtonsListener", "replayGainListener")) {
            assertTrue(name, source.contains("registerOnSharedPreferenceChangeListener($name)"))
            assertTrue(name, source.contains("unregisterOnSharedPreferenceChangeListener($name)"))
        }
        assertTrue(source.contains("refreshCustomLayout()"))
        assertTrue(source.contains("ReplayGainUtil.refreshAfterSettingChange("))
    }

    private fun playingSong(): Player {
        val player = mock<Player>()
        whenever(player.currentMediaItem).thenReturn(MediaItem.Builder().setMediaId("song-1").build())
        whenever(player.currentTimeline).thenReturn(androidx.media3.common.Timeline.EMPTY)
        whenever(player.nextMediaItemIndex).thenReturn(androidx.media3.common.C.INDEX_UNSET)
        return player
    }

    @Test
    fun disabledTakesTheGainOffTheSongThatIsPlaying() {
        val processor = ReplayGainUtil.getAudioProcessor()
        processor.setGainImmediate(-18f) // what a tagged song played at before the switch
        prefs.edit().putString("replay_gain_mode", "disabled").commit()

        ReplayGainUtil.reapplyCurrentTrackGain(playingSong())

        assertEquals(1f, processor.baselineGainLinear, 0.0001f)
    }

    @Test
    fun disabledKeepsOnlyThePreamp() {
        prefs.edit().putString("replay_gain_mode", "disabled").putInt("loudness_preamp", -6).commit()

        ReplayGainUtil.reapplyCurrentTrackGain(playingSong())

        assertEquals(10.0.pow(-6.0 / 20.0).toFloat(), ReplayGainUtil.getAudioProcessor().baselineGainLinear, 0.0001f)
    }

    @Test
    fun anEnabledModeWithNoDataLeavesTheGainAlone() {
        val processor = ReplayGainUtil.getAudioProcessor()
        processor.setGainImmediate(-18f)
        prefs.edit().putString("replay_gain_mode", "track").commit()

        ReplayGainUtil.reapplyCurrentTrackGain(playingSong())

        assertEquals(10.0.pow(-18.0 / 20.0).toFloat(), processor.baselineGainLinear, 0.0001f)
    }

    /** F-024 f: the text says a pre-amp change applies at once, also for a song with no gain data. */
    @Test
    fun aPreampChangeAppliesAtOnceToASongWithNoGainData() {
        val processor = ReplayGainUtil.getAudioProcessor()
        processor.setGainImmediate(-18f)
        prefs.edit().putString("replay_gain_mode", "track").putInt("loudness_preamp", -6).commit()

        ReplayGainUtil.refreshAfterSettingChange(playingSong())

        assertEquals(10.0.pow(-6.0 / 20.0).toFloat(), processor.baselineGainLinear, 0.0001f)
    }

    /** A seek is not a setting change: missing data there only means the header was skipped. */
    @Test
    fun aSeekStillKeepsTheGainOfASongWithNoData() {
        val processor = ReplayGainUtil.getAudioProcessor()
        processor.setGainImmediate(-18f)
        prefs.edit().putString("replay_gain_mode", "track").putInt("loudness_preamp", -6).commit()

        ReplayGainUtil.reapplyCurrentTrackGain(playingSong())

        assertEquals(10.0.pow(-18.0 / 20.0).toFloat(), processor.baselineGainLinear, 0.0001f)
    }
}
