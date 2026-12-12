package com.gesaracino.cithara.ui.adapter

import android.app.Activity
import android.view.ContextThemeWrapper
import android.widget.FrameLayout
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.annotation.GraphicsMode

/**
 * OUX-3.03: a song row that cannot play offline is dimmed and described as "Not available offline", and a row that can
 * play is not. The row is the adapter's own inflated row, and the rule is the one its bind path applies.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class UnavailableRowTest {
    private fun row(): android.view.View {
        val activity = Robolectric.buildActivity(Activity::class.java).create().get().also { it.setTheme(R.style.AppTheme) }
        val themed = ContextThemeWrapper(activity, R.style.AppTheme)
        return SongHorizontalAdapter(null, null, false, false, null)
            .onCreateViewHolder(FrameLayout(themed), 0).itemView
    }

    @Test
    fun anUnavailableRowIsDimmedAndDescribed() {
        val row = row()
        SongHorizontalAdapter.applyOfflineAvailability(row, "Song two", true)
        assertTrue("dimmed", row.alpha < 1f)
        assertEquals("Song two, Not available offline", row.contentDescription.toString())
        assertTrue("still reachable by TalkBack", row.isEnabled && row.importantForAccessibility != android.view.View.IMPORTANT_FOR_ACCESSIBILITY_NO)
    }

    @Test
    fun anUntitledUnavailableRowIsDescribedByTheReasonAlone() {
        val row = row()
        SongHorizontalAdapter.applyOfflineAvailability(row, null, true)
        assertEquals("Not available offline", row.contentDescription.toString())
    }

    @Test
    fun anAvailableRowIsNotDimmed() {
        val row = row()
        SongHorizontalAdapter.applyOfflineAvailability(row, "Song one", false)
        assertEquals(1f, row.alpha, 0f)
        assertNull(row.contentDescription)
    }

    @Test
    fun aReusedRowIsRestoredWhenItsNewSongCanPlay() {
        val row = row()
        SongHorizontalAdapter.applyOfflineAvailability(row, "Song two", true)
        SongHorizontalAdapter.applyOfflineAvailability(row, "Song one", false)
        assertEquals(1f, row.alpha, 0f)
        assertNull(row.contentDescription)
    }
}
