package com.gesaracino.cithara.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.ContextThemeWrapper
import androidx.appcompat.content.res.AppCompatResources
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * Placeholders and illustrations take their colours from the theme: no fixed light grey that
 * stays light in the dark theme, and the `ui_empty_*` illustrations are tinted from the accent
 * colour (`?attr/colorPrimary`) instead of a fixed purple. minSdk is 24, where a theme attribute
 * in a drawable's fill (and in a gradient stop) is resolved with the theme of the inflating context.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ThemedArtTest {
    private val resDir: File = listOf("src/main/res", "app/src/main/res").map { File(it) }.first { it.isDirectory }

    private fun resFiles(): List<File> =
        resDir.walkTopDown().filter { it.isFile && it.extension == "xml" }
            .filter { it.parentFile.name.startsWith("layout") || it.parentFile.name.startsWith("drawable") }.toList()

    private val illustrations = listOf(
        R.drawable.ui_empty_list, R.drawable.ui_empty_podcast, R.drawable.ui_empty_radio_station,
        R.drawable.ui_empty_response, R.drawable.ui_empty_description,
    )

    @Test
    fun noPlaceholderIsAFixedLightGrey() {
        val grey = Regex("""#(?:ff)?dddddd\b|#ddd\b""", RegexOption.IGNORE_CASE)
        val found = resFiles().filter { grey.containsMatchIn(it.readText()) }.map { it.name }

        assertTrue("fixed #dddddd in $found: use ?attr/colorSurfaceVariant", found.isEmpty())
    }

    @Test
    fun theEmptyStateIllustrationsHaveNoFixedPurple() {
        val names = illustrations.map { context().resources.getResourceEntryName(it) + ".xml" }
        val purple = Regex("6c63ff", RegexOption.IGNORE_CASE)
        val found = resFiles().filter { it.name in names && purple.containsMatchIn(it.readText()) }.map { it.name }

        assertTrue("fixed purple in $found: use ?attr/colorPrimary", found.isEmpty())
        assertTrue(
            "the main illustration is tinted from the theme",
            File(resDir, "drawable/ui_empty_list.xml").readText().contains("?attr/colorPrimary"),
        )
    }

    private fun context(): Context =
        ContextThemeWrapper(ApplicationProvider.getApplicationContext<Context>(), R.style.AppTheme)

    private fun draw(id: Int) {
        val drawable = AppCompatResources.getDrawable(context(), id)
        assertNotNull(drawable)
        val bitmap = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
        drawable!!.setBounds(0, 0, 64, 64)
        drawable.draw(Canvas(bitmap))
        assertEquals(64, bitmap.width)
    }

    @Test @Config(sdk = [24])
    fun theIllustrationsInflateAndDrawOnApi24() = illustrations.forEach { draw(it) }

    @Test @Config(sdk = [24], qualifiers = "night")
    fun theIllustrationsInflateAndDrawOnApi24InTheDarkTheme() = illustrations.forEach { draw(it) }

    @Test
    fun theIllustrationsInflateAndDrawOnTheDefaultApi() = illustrations.forEach { draw(it) }
}
