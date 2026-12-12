package com.gesaracino.cithara.ui.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SettingsPageTitleTest {
    @Test
    fun thePagesOwnTitleBeatsTheOneSavedInTheArguments() {
        assertEquals("Aspetto", SettingsPageTitle.resolve("Aspetto", "Appearance"))
    }

    @Test
    fun theSavedTitleIsUsedWhileThePageHasNoScreenYet() {
        assertEquals("Appearance", SettingsPageTitle.resolve(null, "Appearance"))
        assertEquals("Appearance", SettingsPageTitle.resolve("", "Appearance"))
    }

    @Test
    fun noTitleAtAllGivesNull() {
        assertNull(SettingsPageTitle.resolve(null, null))
    }
}
