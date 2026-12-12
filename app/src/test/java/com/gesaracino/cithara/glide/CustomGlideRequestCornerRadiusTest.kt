package com.gesaracino.cithara.glide

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.App
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** F-006: the cover radius is read on every call, so a changed setting applies to the next load. */
@RunWith(AndroidJUnit4::class)
class CustomGlideRequestCornerRadiusTest {
    private val prefs get() = App.getInstance().preferences

    @Before
    fun nothingStored() {
        prefs.edit().clear().commit()
    }

    @Test
    fun withNothingStoredTheRadiusIsTheDefaultSizeSix() {
        assertEquals(6, CustomGlideRequest.cornerRadius())
    }

    @Test
    fun aChangedSizeAppliesToTheNextCallWithoutARestart() {
        for (size in listOf("18", "12", "6")) {
            prefs.edit().putString("rounded_corner_size", size).commit()
            assertEquals(size.toInt(), CustomGlideRequest.cornerRadius())
        }
    }

    @Test
    fun switchingRoundingOffGivesTheSquareOnePixelRadiusAndBackOnRestoresTheSize() {
        prefs.edit().putString("rounded_corner_size", "18").putBoolean("rounded_corner", false).commit()
        assertEquals(1, CustomGlideRequest.cornerRadius())

        prefs.edit().putBoolean("rounded_corner", true).commit()
        assertEquals(18, CustomGlideRequest.cornerRadius())
    }
}
