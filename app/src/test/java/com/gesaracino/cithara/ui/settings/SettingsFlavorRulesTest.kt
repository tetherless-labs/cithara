package com.gesaracino.cithara.ui.settings

import org.junit.Assert.assertEquals
import org.junit.Test

class SettingsFlavorRulesTest {
    @Test
    fun theGitHubBuildHasEverything() {
        assertEquals(setOf("play_purchase_section"), SettingsFlavorRules.hiddenKeys("full"))
    }

    @Test
    fun theLibreBuildHasNoAndroidAuto() {
        assertEquals(setOf("page_android_auto", "play_purchase_section"), SettingsFlavorRules.hiddenKeys("libre"))
    }

    @Test
    fun onlyTheAboutPageConnectsToBilling() {
        assertEquals(true, SettingsFlavorRules.connectsToBilling("page_about", true))
        assertEquals(false, SettingsFlavorRules.connectsToBilling(null, true))
        assertEquals(false, SettingsFlavorRules.connectsToBilling("page_playback", true))
        assertEquals(false, SettingsFlavorRules.connectsToBilling("page_about", false))
    }

    @Test
    fun thePlayBuildHasEverything() {
        assertEquals(emptySet<String>(), SettingsFlavorRules.hiddenKeys("play"))
    }
}
