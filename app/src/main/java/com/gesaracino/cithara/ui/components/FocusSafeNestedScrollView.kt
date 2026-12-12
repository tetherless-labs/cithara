package com.gesaracino.cithara.ui.components

import android.content.Context
import android.util.AttributeSet
import android.util.Log
import android.view.View
import androidx.core.widget.NestedScrollView

/**
 * A [NestedScrollView] that survives a stale focus. On a size change the stock class keeps the
 * focused view on screen and throws "parameter must be a descendant of this view" when that view
 * was removed or recycled while it still held focus (a search replacing its results under an app
 * bar did it). Here a focus that is no longer a real descendant is cleared first, so the layout
 * never throws; a focused descendant is handled by the stock code as before.
 */
class FocusSafeNestedScrollView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : NestedScrollView(context, attrs, defStyleAttr) {

    private var logged = false

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        val focused = findFocus()
        if (focused != null && focused !== this && !isDescendant(focused)) {
            clearFocus()
        }
        try {
            super.onSizeChanged(w, h, oldw, oldh)
        } catch (e: IllegalArgumentException) {
            if (!logged) {
                logged = true
                Log.w(TAG, "Stale focus ignored on a size change", e)
            }
        }
    }

    private fun isDescendant(view: View): Boolean {
        var parent = view.parent
        while (parent != null) {
            if (parent === this) return true
            parent = parent.parent
        }
        return false
    }

    private companion object {
        const val TAG = "FocusSafeNestedScroll"
    }
}
