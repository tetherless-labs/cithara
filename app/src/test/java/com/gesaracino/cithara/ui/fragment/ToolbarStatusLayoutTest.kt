package com.gesaracino.cithara.ui.fragment

import android.content.Context
import android.content.res.Configuration
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.R
import com.google.android.material.chip.Chip
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The toolbar keeps the same geometry online and offline: the offline chip takes the place of the
 * library or server line without making the header taller, so the title, the icon and the tabs
 * added below the toolbar don't move when the connection changes.
 */
@RunWith(AndroidJUnit4::class)
class ToolbarStatusLayoutTest {

    private enum class Status { LINE, CHIP, NONE }

    private data class Geometry(val toolbarHeight: Int, val iconTop: Int, val titleTop: Int, val slotTop: Int)

    private fun context(fontScale: Float): Context {
        val base = ApplicationProvider.getApplicationContext<Context>()
        val config = Configuration(base.resources.configuration).apply { this.fontScale = fontScale }
        return ContextThemeWrapper(base.createConfigurationContext(config), R.style.AppTheme)
    }

    private fun inflate(fontScale: Float, status: Status): View {
        val root = LayoutInflater.from(context(fontScale)).inflate(R.layout.fragment_toolbar, null)
        val line = root.findViewById<TextView>(R.id.toolbar_music_library_text_view)
        val chip = root.findViewById<Chip>(R.id.toolbar_offline_chip)
        line.text = "Navidrome"
        chip.text = "Offline · Navidrome"
        ToolbarFragment.showStatus(line, chip, status == Status.LINE, status == Status.CHIP)
        return root
    }

    private fun layOut(root: View, widthPx: Int) {
        root.measure(
            View.MeasureSpec.makeMeasureSpec(widthPx, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        )
        root.layout(0, 0, root.measuredWidth, root.measuredHeight)
    }

    /** The view's top edge relative to the root, summed up the parent chain. */
    private fun top(view: View): Int {
        var y = 0
        var current: View? = view
        while (current != null) {
            y += current.top
            current = current.parent as? View
        }
        return y
    }

    private fun geometry(fontScale: Float, status: Status, widthPx: Int): Geometry {
        val root = inflate(fontScale, status)
        layOut(root, widthPx)
        val container = root.findViewById<ViewGroup>(R.id.toolbar_title_container)
        val icon = container.getChildAt(0)
        val title = (container.getChildAt(1) as ViewGroup).getChildAt(0)
        return Geometry(
            toolbarHeight = root.findViewById<View>(R.id.toolbar).height,
            iconTop = top(icon),
            titleTop = top(title),
            slotTop = top(root.findViewById(R.id.toolbar_status_slot))
        )
    }

    private fun assertSameGeometry(fontScale: Float, widthPx: Int) {
        val online = geometry(fontScale, Status.LINE, widthPx)
        val offline = geometry(fontScale, Status.CHIP, widthPx)
        val neither = geometry(fontScale, Status.NONE, widthPx)
        assertEquals("offline, font scale $fontScale, width $widthPx", online, offline)
        assertEquals("no status line, font scale $fontScale, width $widthPx", online, neither)
        // The Toolbar must not push a tall title row up and out of its own top edge.
        assertTrue("icon top ${online.iconTop} at font scale $fontScale", online.iconTop >= 0)
        assertTrue("title top ${online.titleTop} at font scale $fontScale", online.titleTop >= 0)
    }

    @Test
    fun onlineAndOfflineHaveTheSameGeometry() = assertSameGeometry(fontScale = 1f, widthPx = 1080)

    @Test
    fun onlineAndOfflineHaveTheSameGeometryWithLargeText() = assertSameGeometry(fontScale = 2f, widthPx = 1080)

    @Test
    fun onlineAndOfflineHaveTheSameGeometryInLandscape() = assertSameGeometry(fontScale = 1f, widthPx = 2400)

    @Test
    fun onlineAndOfflineHaveTheSameGeometryOnANarrowScreen() = assertSameGeometry(fontScale = 1.3f, widthPx = 720)

    @Test
    fun theStatusLineHoldsTheChipWithoutTouchTargetPadding() {
        val root = inflate(1f, Status.CHIP)
        layOut(root, 1080)
        val chip = root.findViewById<Chip>(R.id.toolbar_offline_chip)
        val slot = root.findViewById<View>(R.id.toolbar_status_slot)
        val density = root.resources.displayMetrics.density

        // The 48 dp touch-target padding that made the header taller is gone (the whole title row
        // takes the taps instead), so the chip is only as tall as its own background and text.
        assertFalse(chip.shouldEnsureMinTouchTargetSize())
        assertTrue("chip height ${chip.height}px is below the 48 dp touch target", chip.height < 48 * density)
        assertTrue("the chip fits inside the status line", chip.height <= slot.height)
    }
}
