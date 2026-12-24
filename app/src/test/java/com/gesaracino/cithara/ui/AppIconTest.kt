package com.gesaracino.cithara.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.VectorDrawable
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.BuildConfig
import com.gesaracino.cithara.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AppIconTest {
    private val soundboxColor = if (BuildConfig.FLAVOR == "libre") Color.rgb(46, 125, 50) else Color.RED
    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private val inAppIcons = listOf(R.drawable.ic_splash_cithara, R.drawable.ic_toolbar_tempo)

    @Test
    @Config(sdk = [24])
    fun legacyLauncherBitmapsContainTheFlavorPalette() {
        for (resource in listOf(R.mipmap.ic_launcher, R.mipmap.ic_launcher_round)) {
            val bitmap = BitmapFactory.decodeResource(context.resources, resource)
            assertEquals(
                context.resources.getResourceName(resource),
                soundboxColor,
                bitmap.getPixel(bitmap.width / 2, bitmap.height * 2 / 3),
            )
        }
    }

    @Test
    @Config(sdk = [24])
    fun inAppIconsInflateOnTheMinimumApi() {
        // Robolectric's native VectorDrawable renderer starts at API 26.
        for (resource in inAppIcons + R.drawable.ic_stat_cithara) {
            assertTrue(context.resources.getResourceName(resource), context.getDrawable(resource) is VectorDrawable)
        }
    }

    @Test
    @Config(sdk = [34])
    fun adaptiveAndInAppIconsRenderTheFlavorPalette() {
        for (resource in inAppIcons + listOf(R.mipmap.ic_launcher, R.mipmap.ic_launcher_round)) {
            assertEquals(context.resources.getResourceName(resource), soundboxColor, draw(resource).getPixel(128, 170))
        }
        assertEquals(Color.WHITE, draw(R.drawable.ic_stat_cithara).getPixel(128, 170))
        val monochrome = draw(R.drawable.ic_launcher_monochrome)
        assertEquals(Color.BLACK, monochrome.getPixel(128, 170))
        assertEquals(Color.TRANSPARENT, monochrome.getPixel(24, 24))
    }

    private fun draw(resource: Int): Bitmap {
        val drawable = requireNotNull(context.getDrawable(resource))
        return Bitmap.createBitmap(256, 256, Bitmap.Config.ARGB_8888).also { bitmap ->
            drawable.setBounds(0, 0, bitmap.width, bitmap.height)
            drawable.draw(Canvas(bitmap))
        }
    }
}
