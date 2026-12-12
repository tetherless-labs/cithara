package com.gesaracino.cithara.ui.section

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.gesaracino.cithara.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/** The bar colours of the Flashback and Genre cards: Flashback by how far back, genres by name. */
@RunWith(RobolectricTestRunner::class)
class CardColorsTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test
    fun thisDecadeIsTheFirstStepAndEachDecadeBackTheNext() {
        assertEquals(0, CardColors.ageStep(2020, 2026))
        assertEquals(1, CardColors.ageStep(2010, 2026))
        assertEquals(3, CardColors.ageStep(1990, 2026))
        assertEquals(6, CardColors.ageStep(1960, 2026))
    }

    @Test
    fun aNewOlderDecadeJoinsTheDeepestStep() {
        assertEquals(6, CardColors.ageStep(1950, 2026))
        assertEquals(6, CardColors.ageStep(1940, 2026))
        assertEquals(6, CardColors.ageStep(1900, 2026))
    }

    @Test
    fun aNewDecadeStartingMovesEveryOtherOneAStepBack() {
        assertEquals(0, CardColors.ageStep(2030, 2031))
        assertEquals(1, CardColors.ageStep(2020, 2031))
        assertEquals(2, CardColors.ageStep(2010, 2031))
    }

    @Test
    fun aDecadeFromTheFutureCountsAsThisOne() {
        assertEquals(0, CardColors.ageStep(2030, 2026))
    }

    @Test
    fun aYearInsideADecadeTakesThatDecadesStep() {
        assertEquals(CardColors.ageStep(1980, 2026), CardColors.ageStep(1987, 2026))
    }

    @Test
    fun aGenreAlwaysGetsTheSameColourWhateverElseIsInTheLibrary() {
        val before = CardColors.genreSlot("Synth-pop")
        CardColors.genreSlot("A genre that just arrived")
        assertEquals(before, CardColors.genreSlot("Synth-pop"))
        assertEquals(0, CardColors.genreSlot("Synth-pop"))
        assertEquals(7, CardColors.genreSlot("Post-Punk"))
    }

    @Test
    fun everyGenreNameGetsOneOfTheColours() {
        for (name in listOf("Rock", "Pop", "Cantautori", "", "Ünïcödé", "a very long genre name with spaces")) {
            assertTrue(CardColors.genreSlot(name) in 0 until CardColors.GENRE_COLORS)
        }
        assertEquals(CardColors.genreSlot(""), CardColors.genreSlot(null))
    }

    @Test
    fun theColourListsHaveOneColourPerStepAndSlot() {
        assertEquals(CardColors.AGE_STEPS, context.resources.obtainTypedArray(R.array.flashback_age_colors).let { it.length().also { _ -> it.recycle() } })
        assertEquals(CardColors.GENRE_COLORS, context.resources.obtainTypedArray(R.array.genre_colors).let { it.length().also { _ -> it.recycle() } })
    }

    @Test
    fun theColoursResolveAndDiffer() {
        val ages = (0 until CardColors.AGE_STEPS).map { context.getColor(ageId(it)) }
        assertEquals(CardColors.AGE_STEPS, ages.toSet().size)
        assertNotEquals(0, CardColors.genreColor(context, "Rock"))
        assertEquals(context.getColor(R.color.genre_color_0), CardColors.genreColor(context, "Synth-pop"))
    }

    @Test
    @Config(qualifiers = "night")
    fun theDarkThemeHasItsOwnColours() {
        assertEquals(0xFFA9C8F5.toInt(), context.getColor(R.color.flashback_age_0))
        assertEquals(0xFFABC7FF.toInt(), CardColors.genreColor(context, "Synth-pop"))
    }

    @Test
    fun theThreeCardListsColourTheirBar() {
        val root = listOf(".", "app").map { File(it) }.first { File(it, "src/main/java").isDirectory }
        val adapters = File(root, "src/main/java/com/gesaracino/cithara/ui/adapter")
        assertTrue(File(adapters, "YearAdapter.java").readText().contains("accentBar.setBackgroundColor(CardColors.ageColor("))
        for (name in listOf("GenreAdapter.java", "GenreCatalogueAdapter.java")) {
            assertTrue(name, File(adapters, name).readText().contains("accentBar.setBackgroundColor(CardColors.genreColor("))
        }
    }

    private fun ageId(step: Int): Int = when (step) {
        0 -> R.color.flashback_age_0
        1 -> R.color.flashback_age_1
        2 -> R.color.flashback_age_2
        3 -> R.color.flashback_age_3
        4 -> R.color.flashback_age_4
        5 -> R.color.flashback_age_5
        else -> R.color.flashback_age_6
    }
}
