package com.gesaracino.cithara.ui.offline

import android.util.TypedValue
import android.view.View
import android.view.ViewTreeObserver
import android.widget.ImageButton
import android.widget.TextView
import androidx.appcompat.widget.Toolbar
import androidx.core.view.isGone
import com.google.android.material.appbar.AppBarLayout
import kotlin.math.roundToInt

/**
 * Puts the connection chip of the artist page in its collapsing header without narrowing the name.
 *
 * The chip is a pinned child of the CollapsingToolbarLayout, a sibling of the toolbar and not a child
 * of it: a toolbar child shares the row of the collapsed title (the layout measures that title on a
 * view inside the toolbar), so a chip at the toolbar's end cut the name short, open and collapsed.
 * Outside the toolbar the name keeps the whole width between Back and the menu.
 *
 * Header open: the chip is in the bar, next to Back and centred in its first line, over the photo.
 * Collapsed: the chip is under the name, at its left edge, and the bar is taller by the room it
 * needs, while the chip shows. The name stays in the bar's first line (the toolbar's title margin
 * at the bottom takes the extra room away from the title's area). In between, over the last part
 * of the collapse, the chip glides from one place to the other.
 *
 * The chip is placed only by translations, which need no layout pass; the toolbar's height and title
 * margin (a layout change) are applied from an OnPreDrawListener, which cancels that frame, because
 * a request made during a layout is dropped.
 */
object ArtistHeaderChip {
    /** The chip starts gliding when this fraction of the header's collapse is done, and arrives at the end. */
    const val TRANSITION_START = 0.7f

    /** The visible chip starts this far under the title (as on the other screens). */
    private const val GAP_DP = 1

    private const val VISIBLE_CHIP_DP = 28
    private const val TOUCH_TARGET_DP = 48
    private const val FALLBACK_NAV_END_DP = 56
    private const val FALLBACK_TITLE_LINE_DP = 28

    /** 0 while the header is open, 1 once it is collapsed: [offset] is the app bar's (zero or negative) offset, [range] its total scroll range. */
    @JvmStatic
    fun progress(offset: Int, range: Int): Float {
        if (range <= 0) return 0f
        val collapsed = (-offset).coerceIn(0, range).toFloat() / range
        return ((collapsed - TRANSITION_START) / (1f - TRANSITION_START)).coerceIn(0f, 1f)
    }

    /** The chip view's top with the header open: centred in the bar's first line ([bar] tall). */
    @JvmStatic
    fun openTop(bar: Int, chipHeight: Int): Int = (bar - chipHeight) / 2

    /**
     * The chip view's top when collapsed: the visible chip [gap] under the title, which is [titleHeight]
     * tall and centred in the first line ([bar]); [chipInset] is the space between the chip view's top
     * and the visible chip.
     */
    @JvmStatic
    fun collapsedTop(bar: Int, titleHeight: Int, chipInset: Int, gap: Int): Int =
        (bar + titleHeight) / 2 + gap - chipInset

    /** How much taller than the [bar] the collapsed bar must be for the chip view at [collapsedTop] to fit. */
    @JvmStatic
    fun growth(bar: Int, collapsedTop: Int, chipHeight: Int): Int = (collapsedTop + chipHeight - bar).coerceAtLeast(0)

    /** The chip view's top at [progress] between the two places. */
    @JvmStatic
    fun top(progress: Float, openTop: Int, collapsedTop: Int): Int = openTop + ((collapsedTop - openTop) * progress).roundToInt()

    /** Places [chip] for [appBar]'s header; [toolbar] is the pinned bar that Back and the menu are in. */
    @JvmStatic
    fun attach(appBar: AppBarLayout, toolbar: Toolbar, chip: View): Controller = Controller(appBar, toolbar, chip)

    class Controller internal constructor(
        private val appBar: AppBarLayout,
        private val toolbar: Toolbar,
        private val chip: View,
    ) {
        private val bar: Int = (toolbar.layoutParams.height.takeIf { it > 0 } ?: toolbar.minimumHeight)
        private var offset = 0
        private var updating = false
        private var observer: ViewTreeObserver? = null
        private var titleHeight = -1

        private val onLayout = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            if (!chip.isAttachedToWindow) update()
        }
        private val onPreDraw = ViewTreeObserver.OnPreDrawListener { !update() }

        init {
            appBar.addOnOffsetChangedListener { _, value ->
                offset = value
                if (!chip.isAttachedToWindow) update() else place()
            }
            chip.addOnLayoutChangeListener(onLayout)
            toolbar.addOnLayoutChangeListener(onLayout)
            chip.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(v: View) = register()
                override fun onViewDetachedFromWindow(v: View) = unregister()
            })
            if (chip.isAttachedToWindow) register()
        }

        private fun register() {
            unregister()
            observer = chip.viewTreeObserver.also { it.addOnPreDrawListener(onPreDraw) }
        }

        private fun unregister() {
            observer?.let { if (it.isAlive) it.removeOnPreDrawListener(onPreDraw) }
            observer = null
        }

        private fun density() = chip.resources.displayMetrics.density

        /** The chip view's own height: the touch target, or 48 dp until it was measured. */
        private fun chipHeight(): Int = if (chip.height > 0) chip.height else (TOUCH_TARGET_DP * density()).toInt()

        /** The space between the chip view's top and the visible chip (the touch target's padding). */
        private fun chipInset(): Int {
            val bounds = (chip as? com.google.android.material.chip.Chip)?.chipDrawable?.bounds
            if (bounds != null && !bounds.isEmpty && chip.height > 0) return bounds.top.coerceAtLeast(0)
            return ((chipHeight() - VISIBLE_CHIP_DP * density()) / 2).toInt().coerceAtLeast(0)
        }

        /** The height of the collapsed title's line: the layout's default collapsed appearance, TitleLarge. */
        private fun titleHeight(): Int {
            if (titleHeight > 0) return titleHeight
            val density = density()
            val value = TypedValue()
            val line = TextView(chip.context).run {
                if (chip.context.theme.resolveAttribute(com.google.android.material.R.attr.textAppearanceTitleLarge, value, true)) {
                    setTextAppearance(value.resourceId)
                }
                lineHeight
            }
            titleHeight = if (line > 0) line else (FALLBACK_TITLE_LINE_DP * density).toInt()
            return titleHeight
        }

        private fun collapsedTop(): Int = collapsedTop(bar, titleHeight(), chipInset(), (GAP_DP * density()).toInt())

        /** The extra height of the bar now: nothing while the chip is gone. */
        val growthNow: Int get() = if (chip.isGone) 0 else growth(bar, collapsedTop(), chipHeight())

        /** Applies the bar's height and the chip's place. Returns true when it changed the layout (a new frame is needed). */
        fun update(): Boolean {
            if (updating) return false
            updating = true
            try {
                val grow = growthNow
                var changed = false
                val params = toolbar.layoutParams
                if (params != null && params.height != bar + grow) {
                    params.height = bar + grow
                    toolbar.layoutParams = params
                    changed = true
                }
                if (toolbar.titleMarginBottom != grow) {
                    toolbar.titleMarginBottom = grow
                    changed = true
                }
                place()
                return changed
            } finally {
                updating = false
            }
        }

        /** Moves the chip for the app bar's offset and for the toolbar's start edge of the title. */
        private fun place() {
            if (chip.isGone) return
            val progress = progress(offset, appBar.totalScrollRange)
            val target = top(progress, openTop(bar, chipHeight()), collapsedTop())
            val start = titleStart()
            chip.translationX = if (toolbar.layoutDirection == View.LAYOUT_DIRECTION_RTL) -start.toFloat() else start.toFloat()
            // The pinned chip is laid out at the top of the screen whatever the offset: the translation is its place in the bar.
            chip.translationY = target.toFloat()
        }

        /** The collapsed title's start edge: the end of the navigation button plus the toolbar's title margin. */
        private fun titleStart(): Int {
            val rtl = toolbar.layoutDirection == View.LAYOUT_DIRECTION_RTL
            var end = -1
            for (i in 0 until toolbar.childCount) {
                val child = toolbar.getChildAt(i)
                if (child !is ImageButton || child.isGone || child.width <= 0) continue
                val center = (child.left + child.right) / 2
                val atStart = if (rtl) center > toolbar.width / 2 else center < toolbar.width / 2
                if (!atStart) continue
                val childEnd = if (rtl) toolbar.width - child.left else child.right
                if (end < 0 || childEnd > end) end = childEnd
            }
            if (end < 0) end = (FALLBACK_NAV_END_DP * density()).toInt()
            return end + toolbar.titleMarginStart
        }
    }
}
