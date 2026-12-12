package com.gesaracino.cithara.helper

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ThemeChoiceTest {
    private val titles = arrayOf("Light", "Dark", "System default")
    private val values = arrayOf("light", "dark", "default")
    private val format = "%1\$s · %2\$s"

    @Test
    fun colourChoiceNeedsAndroid12() {
        assertFalse(ThemeChoice.supportsColorChoice(24))
        assertFalse(ThemeChoice.supportsColorChoice(30))
        assertTrue(ThemeChoice.supportsColorChoice(31))
        assertTrue(ThemeChoice.supportsColorChoice(37))
    }

    @Test
    fun colourSourceFollowsTheOrderTheHelperApplies() {
        assertEquals(ThemeChoice.ColorSource.WALLPAPER, ThemeChoice.colorSource(true, "HEX:#FF5722"))
        assertEquals(ThemeChoice.ColorSource.WALLPAPER, ThemeChoice.colorSource(true, "DYNAMIC"))
        assertEquals(ThemeChoice.ColorSource.CUSTOM, ThemeChoice.colorSource(false, "HEX:#FF5722"))
        assertEquals(ThemeChoice.ColorSource.DEFAULT, ThemeChoice.colorSource(false, "DYNAMIC"))
        assertEquals(ThemeChoice.ColorSource.DEFAULT, ThemeChoice.colorSource(false, ""))
        assertEquals(ThemeChoice.ColorSource.DEFAULT, ThemeChoice.colorSource(false, null))
    }

    @Test
    fun swatchTurnsDynamicOffOnlyWhenItIsOn() {
        assertTrue(ThemeChoice.swatchTurnsDynamicOff(true))
        assertFalse(ThemeChoice.swatchTurnsDynamicOff(false))
    }

    @Test
    fun summaryNamesModeAndColourSource() {
        assertEquals("System default · Wallpaper colours",
            ThemeChoice.summary(ThemeChoice.modeTitle("default", titles, values), "Wallpaper colours", format))
        assertEquals("Dark · Custom colour",
            ThemeChoice.summary(ThemeChoice.modeTitle("dark", titles, values), "Custom colour", format))
        assertEquals("Light · Default colours",
            ThemeChoice.summary(ThemeChoice.modeTitle("light", titles, values), "Default colours", format))
    }

    @Test
    fun summaryShowsOnlyTheModeWhereColoursCannotBeChosen() {
        assertEquals("Dark", ThemeChoice.summary("Dark", null, format))
    }

    @Test
    fun unknownModeShowsItsRawValue() {
        assertEquals("sepia", ThemeChoice.modeTitle("sepia", titles, values))
    }

    private val listValues = listOf("default", "en", "it", "pt-BR")

    @Test
    fun noApplicationLocaleMeansSystemLanguage() {
        assertEquals("default", ThemeChoice.languageValueInUse("", listValues))
    }

    @Test
    fun applicationLocaleMatchesTheListByTagOrLanguage() {
        assertEquals("it", ThemeChoice.languageValueInUse("it-IT", listValues))
        assertEquals("it", ThemeChoice.languageValueInUse("it", listValues))
        assertEquals("pt-BR", ThemeChoice.languageValueInUse("pt-BR", listValues))
        assertEquals("it", ThemeChoice.languageValueInUse("it-IT,en-US", listValues))
    }

    @Test
    fun aLanguageTheListDoesNotOfferIsLeftAlone() {
        assertNull(ThemeChoice.languageValueInUse("ja-JP", listValues))
    }
}
