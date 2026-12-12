package com.gesaracino.cithara.ui.components

import android.app.Activity
import android.view.View
import android.widget.FrameLayout
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric

/** The scroll view must not throw when its focused view is gone, and keeps a real focus. */
@RunWith(AndroidJUnit4::class)
class FocusSafeNestedScrollViewTest {

    private fun scroll(activity: Activity): FocusSafeNestedScrollView {
        val scroll = FocusSafeNestedScrollView(activity)
        activity.setContentView(scroll)
        return scroll
    }

    private fun focusable(activity: Activity): View = View(activity).apply {
        isFocusable = true
        isFocusableInTouchMode = true
    }

    @Test
    fun staleFocusedViewDoesNotThrowOnSizeChange() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val scroll = scroll(activity)
        val box = FrameLayout(activity)
        scroll.addView(box)
        val child = focusable(activity)
        box.addView(child)
        child.requestFocus()

        // The framework keeps the focused child of a group in mFocused; make it a detached view.
        val orphan = focusable(activity)
        val field = android.view.ViewGroup::class.java.getDeclaredField("mFocused")
        field.isAccessible = true
        field.set(scroll, orphan)
        orphan.requestFocus()

        scroll.layout(0, 0, 200, 300)
        scroll.layout(0, 0, 200, 150)

        assertNull(scroll.findFocus())
    }

    @Test
    fun focusedDescendantKeepsItsFocusOnSizeChange() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val scroll = scroll(activity)
        val box = FrameLayout(activity)
        scroll.addView(box)
        val child = focusable(activity)
        box.addView(child)
        child.requestFocus()

        scroll.layout(0, 0, 200, 300)
        scroll.layout(0, 0, 200, 150)

        assertSame(child, scroll.findFocus())
    }
}
