package com.gesaracino.cithara.glide

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith

/** F-027: the other sizes a cover is tried at, from the cache only, when the requested size cannot be served. */
@RunWith(AndroidJUnit4::class)
class CoverFallbackTest {

    @Test
    fun aCoverCachedAt500IsTriedWhenTheRequestIsFor300() {
        val sizes = CoverFallback.sizesFor(300, configured = listOf(300, 300, 500), offered = listOf(-1, 500, 300))

        assertEquals(listOf(500, -1), sizes)
    }

    @Test
    fun thePrimarySizeIsNeverRepeated() {
        val sizes = CoverFallback.sizesFor(500, configured = listOf(500, 500, 500), offered = listOf(-1, 500, 300))

        assertFalse(sizes.contains(500))
        assertEquals(listOf(-1, 300), sizes)
    }

    @Test
    fun theConfiguredSizesComeBeforeTheOfferedOnesWithoutRepeats() {
        val sizes = CoverFallback.sizesFor(-1, configured = listOf(300, 500, 300), offered = listOf(-1, 500, 300))

        assertEquals(listOf(300, 500), sizes)
    }

    @Test
    fun aConfiguredSizeThatIsNotOfferedIsStillTried() {
        val sizes = CoverFallback.sizesFor(500, configured = listOf(128), offered = listOf(-1, 500, 300))

        assertEquals(listOf(128, -1, 300), sizes)
    }

    @Test
    fun theRequestsKeepTheSameIdAndChangeOnlyTheSize() {
        val urls = CoverFallback.urlsFor("al-1", listOf(500, -1)) { id, size -> "x/$id/$size" }

        assertEquals(listOf("x/al-1/500", "x/al-1/-1"), urls)
    }

    @Test
    fun theOfferedSizesAreTheValuesOfTheSettings() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val fromArray = context.resources.getStringArray(R.array.pref_image_size_values).map { it.toInt() }

        assertEquals(fromArray, CoverFallback.OFFERED_SIZES)
    }
}
