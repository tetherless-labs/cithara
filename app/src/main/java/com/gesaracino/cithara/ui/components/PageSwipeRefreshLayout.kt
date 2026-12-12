package com.gesaracino.cithara.ui.components

import android.content.Context
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import androidx.annotation.VisibleForTesting
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import com.google.android.material.appbar.AppBarLayout

/**
 * A [SwipeRefreshLayout] for a page whose content is more than one scrolling view: a collapsing
 * header ([AppBarLayout] in a `CoordinatorLayout`) over a list, or two panes side by side in
 * landscape. It goes around the whole content of the page, and [setScrollTargets] says which views
 * decide whether the content is at its top.
 *
 * The content can scroll up when the app bar is not fully expanded, or when a visible scroller can
 * scroll up. A gesture that starts while it can scroll up never starts a refresh, also when the
 * content reaches its top during that same gesture: dragging a collapsed header open must not turn
 * into a refresh half-way (and the stock class would start the drag from a stale position).
 */
class PageSwipeRefreshLayout @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : SwipeRefreshLayout(context, attrs) {

    private var appBar: AppBarLayout? = null
    private var scrollers: List<View> = emptyList()

    /** The vertical offset the app bar last reported: 0 is fully expanded. */
    @VisibleForTesting
    internal var appBarOffset = 0
        private set

    /** The answer at the `ACTION_DOWN` of the gesture in progress; true keeps it from refreshing. */
    private var blockedAtDown = false

    private val offsetListener = AppBarLayout.OnOffsetChangedListener { _, verticalOffset ->
        appBarOffset = verticalOffset
    }

    /**
     * Sets the views that tell whether the content is at its top, replacing the earlier ones and
     * removing the earlier offset listener.
     *
     * @param appBar the collapsing header, or null when the page has none
     * @param scrollers the scrolling views (lists, scroll views); null entries are ignored
     */
    fun setScrollTargets(appBar: AppBarLayout?, vararg scrollers: View?) {
        this.appBar?.removeOnOffsetChangedListener(offsetListener)
        this.appBar = appBar
        this.scrollers = scrollers.filterNotNull()
        appBarOffset = 0
        if (isAttachedToWindow) appBar?.addOnOffsetChangedListener(offsetListener)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        // Added again here, and removed on detach, so a detached page leaves no listener behind.
        appBar?.let {
            it.removeOnOffsetChangedListener(offsetListener)
            it.addOnOffsetChangedListener(offsetListener)
        }
    }

    override fun onDetachedFromWindow() {
        appBar?.removeOnOffsetChangedListener(offsetListener)
        super.onDetachedFromWindow()
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (ev.actionMasked == MotionEvent.ACTION_DOWN) blockedAtDown = contentCanScrollUp()
        return super.dispatchTouchEvent(ev)
    }

    override fun canChildScrollUp(): Boolean = blockedAtDown || contentCanScrollUp()

    private fun contentCanScrollUp(): Boolean =
        appBarOffset != 0 || scrollers.any { isVisibleWithin(it) && it.canScrollVertically(-1) }

    /** True when [view] and every parent up to this layout is VISIBLE (works before attachment too). */
    private fun isVisibleWithin(view: View): Boolean {
        var current: View = view
        while (true) {
            if (current.visibility != VISIBLE) return false
            if (current === this) return true
            current = current.parent as? ViewGroup ?: return true
        }
    }
}
