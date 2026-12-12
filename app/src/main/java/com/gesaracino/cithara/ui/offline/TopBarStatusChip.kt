package com.gesaracino.cithara.ui.offline

import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.ImageButton
import android.widget.TextView
import androidx.appcompat.widget.ActionMenuView
import androidx.appcompat.widget.Toolbar
import androidx.core.view.isGone
import androidx.core.view.isNotEmpty
import com.google.android.material.chip.Chip

/**
 * Puts the connection chip of a page in its top bar: under the title, as on Home, while the bar
 * itself stays exactly as it is (its own title, Back, the actions and the search field).
 *
 * The chip is the toolbar's next sibling in a vertical LinearLayout (the layouts include it right
 * after the toolbar, `gone` while online) and this helper only gives it margins, computed from the
 * real toolbar:
 * - [Mode.UNDER_TITLE]: the chip's left edge is the title's left edge and the visible chip starts
 *   where the title's text view ends (or where an open search field ends, if lower). A negative top
 *   margin pulls the chip's 48 dp touch target up into the bar, so the visible 28 dp chip sits under
 *   the title and the area ends about 10 dp under it. The bar does not move.
 * - [Mode.IN_TITLE_SLOT]: the chip is centred in the bar's row where the title will be, and its net
 *   height is 0, so neither the bar nor the content moves. For a page whose bar has no title yet.
 *
 * The margins are applied outside the layout pass (a view's layout request made while it is being
 * laid out is dropped): while the chip is attached, an OnPreDrawListener computes them before every
 * frame and, when they changed, applies them and cancels that frame, so nothing is drawn in the
 * wrong place. A chip that is not attached (a unit test laying views out by hand) is updated from the
 * layout listeners instead.
 *
 * The title is found as the toolbar's own title text view (the direct child showing the title).
 * Where there is none (an empty title, or an open search field that took the toolbar's title away)
 * the last known position, the nav button's end plus the title margin, or a constant that is right
 * at font scale 1, stands in.
 *
 * An open search field (a SearchView of either kind, in the toolbar or its action menu, not
 * iconified) puts the chip under the search row at its full width, and counts as "the bar has a
 * title" for [modeFor]; it is not an action that the chip must keep clear of.
 */
object TopBarStatusChip {
    enum class Mode { UNDER_TITLE, IN_TITLE_SLOT }

    /** Margins in px: the chip's own, relative to its parent (start/end follow the layout direction). */
    data class Margins(val start: Int, val top: Int, val end: Int, val bottom: Int)

    /** The visible chip starts this far under the title's text view (0 to 2 dp, as on Home). */
    private const val GAP_DP = 1

    /** Right at font scale 1: the title's start (nav button 56 dp, then 4 dp), and its bottom in a 64 dp bar. */
    private const val FALLBACK_TITLE_START_DP = 60
    private const val FALLBACK_TITLE_BOTTOM_DP = 46

    /** The visible chip is this tall when it cannot be read from the chip. */
    private const val VISIBLE_CHIP_DP = 28

    /** Keeps the chip clear of the toolbar's actions, and at least this wide. */
    private const val ACTIONS_GAP_DP = 8
    private const val MIN_CHIP_WIDTH_DP = 120

    /**
     * Margins for [Mode.UNDER_TITLE]. [titleStart] is the title's start edge from the toolbar's
     * start edge, [titleBottom] the bottom of its text view (or of the open search field, if lower)
     * from the toolbar's top, [chipInset] the space between the chip view's top (and bottom) and the
     * visible chip, [gap] the distance between that bottom and the visible chip's top, [endReserve]
     * the room to keep free at the end (the actions).
     */
    @JvmStatic
    fun underTitle(
        titleStart: Int,
        titleBottom: Int,
        toolbarHeight: Int,
        chipInset: Int,
        gap: Int,
        endReserve: Int,
    ): Margins = Margins(
        start = titleStart,
        top = titleBottom + gap - chipInset - toolbarHeight,
        end = endReserve,
        bottom = 0,
    )

    /**
     * Margins for [Mode.IN_TITLE_SLOT]: the chip view ([chipHeight]) vertically centred in the
     * toolbar's row ([toolbarHeight]), net height 0 (top + height + bottom = 0).
     */
    @JvmStatic
    fun inTitleSlot(titleStart: Int, toolbarHeight: Int, chipHeight: Int, endReserve: Int): Margins {
        val top = -(toolbarHeight + chipHeight) / 2
        return Margins(start = titleStart, top = top, end = endReserve, bottom = -top - chipHeight)
    }

    /**
     * The mode of a page whose bar shows its name only after the big title has scrolled under it
     * (album, playlist): in the title's slot while the bar has no title and no search field is open,
     * under the title otherwise. The one place that decision is made.
     */
    @JvmStatic
    fun modeFor(nameInBar: Boolean, searchOpen: Boolean): Mode =
        if (!nameInBar && !searchOpen) Mode.IN_TITLE_SLOT else Mode.UNDER_TITLE

    /** [chip] under the title of [toolbar], for a page whose bar always has its title. */
    @JvmStatic
    fun attach(toolbar: Toolbar, chip: View): Controller = Controller(toolbar, chip, Mode.UNDER_TITLE, scrolled = false)

    /** [chip] for a page whose title is empty until the big name scrolled under the bar ([Controller.setNameInBar]). */
    @JvmStatic
    fun attachScrolled(toolbar: Toolbar, chip: View): Controller =
        Controller(toolbar, chip, modeFor(nameInBar = false, searchOpen = false), scrolled = true)

    class Controller internal constructor(
        private val toolbar: Toolbar,
        private val chip: View,
        initial: Mode,
        private val scrolled: Boolean,
    ) {
        private var mode = initial
        private var nameInBar = false
        private var updating = false
        private var observer: ViewTreeObserver? = null

        // Where the title was the last time the toolbar showed it: an open search field removes the
        // title from the toolbar, and the chip must not jump when that happens.
        private var knownTitleStart = -1
        private var knownTitleBottom = -1

        private val onLayout = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            // Attached, the next frame's pre-draw does it: a request made during a layout is lost.
            if (!chip.isAttachedToWindow) update()
        }

        private val onPreDraw = ViewTreeObserver.OnPreDrawListener { !update() }

        /** The mode now in force. */
        val currentMode: Mode get() = mode

        init {
            toolbar.addOnLayoutChangeListener(onLayout)
            chip.addOnLayoutChangeListener(onLayout)
            for (i in 0 until toolbar.childCount) toolbar.getChildAt(i).addOnLayoutChangeListener(onLayout)
            // A title view is created when the title stops being empty, and an action menu when the menu is inflated.
            toolbar.setOnHierarchyChangeListener(object : ViewGroup.OnHierarchyChangeListener {
                override fun onChildViewAdded(parent: View?, child: View?) {
                    child?.addOnLayoutChangeListener(onLayout)
                }

                override fun onChildViewRemoved(parent: View?, child: View?) {
                    child?.removeOnLayoutChangeListener(onLayout)
                }
            })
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

        /** The bar's title is (true) or is not (false) showing the page's name. Only for [attachScrolled]. */
        fun setNameInBar(value: Boolean) {
            if (nameInBar == value) return
            nameInBar = value
            requestUpdate()
        }

        /** Updates now when nothing draws on its own account, else on the next frame (this may be called during a layout). */
        private fun requestUpdate() {
            if (chip.isAttachedToWindow) toolbar.invalidate() else update()
        }

        /**
         * Computes the margins from the toolbar as laid out now and applies them if they changed.
         * Returns true when it changed them (a new layout is then needed).
         */
        fun update(): Boolean {
            if (updating || chip.isGone || toolbar.height <= 0) return false
            val params = chip.layoutParams as? ViewGroup.MarginLayoutParams ?: return false
            updating = true
            try {
                val density = chip.resources.displayMetrics.density
                val title = titleView()
                if (title != null) {
                    knownTitleStart = if (rtl()) toolbar.width - title.right else title.left
                    knownTitleBottom = title.bottom
                }
                val searchBottom = openSearchBottom()
                if (scrolled) mode = modeFor(nameInBar, searchBottom >= 0)
                val titleStart = titleStart(density)
                val reserve = if (searchBottom >= 0) 0 else endReserve(titleStart, density)
                val margins = when (mode) {
                    Mode.UNDER_TITLE -> underTitle(
                        titleStart = titleStart,
                        titleBottom = maxOf(
                            title?.bottom ?: knownTitleBottom.takeIf { it > 0 } ?: (FALLBACK_TITLE_BOTTOM_DP * density).toInt(),
                            searchBottom,
                        ),
                        toolbarHeight = toolbar.height,
                        chipInset = chipInset(density),
                        gap = (GAP_DP * density).toInt(),
                        endReserve = reserve,
                    )
                    Mode.IN_TITLE_SLOT -> inTitleSlot(
                        titleStart = titleStart,
                        toolbarHeight = toolbar.height,
                        chipHeight = chipHeight(density),
                        endReserve = reserve,
                    )
                }
                if (params.marginStart == margins.start && params.topMargin == margins.top &&
                    params.marginEnd == margins.end && params.bottomMargin == margins.bottom
                ) {
                    return false
                }
                params.marginStart = margins.start
                params.topMargin = margins.top
                params.marginEnd = margins.end
                params.bottomMargin = margins.bottom
                chip.layoutParams = params
                return true
            } finally {
                updating = false
            }
        }

        private fun rtl() = toolbar.layoutDirection == View.LAYOUT_DIRECTION_RTL

        /** The toolbar's title text view: the direct child that shows the title. */
        private fun titleView(): TextView? {
            val title = toolbar.title?.toString().orEmpty()
            if (title.isEmpty()) return null
            for (i in 0 until toolbar.childCount) {
                val child = toolbar.getChildAt(i)
                if (child is TextView && !child.isGone && child.text.toString() == title && child.width > 0) return child
            }
            return null
        }

        /**
         * The bottom, from the toolbar's top, of the search field that is open in the toolbar (in the
         * toolbar itself or in its action menu: a SearchView, androidx or framework, that is not
         * iconified), or -1 when none is.
         */
        private fun openSearchBottom(): Int = openSearchBottom(toolbar, 0)

        private fun openSearchBottom(group: ViewGroup, groupTop: Int): Int {
            for (i in 0 until group.childCount) {
                val child = group.getChildAt(i)
                if (child.isGone) continue
                val open = when (child) {
                    is androidx.appcompat.widget.SearchView -> !child.isIconified
                    is android.widget.SearchView -> !child.isIconified
                    else -> false
                }
                if (open && child.height > 0) return groupTop + child.bottom
                if (child is ViewGroup && child !is androidx.appcompat.widget.SearchView && child !is android.widget.SearchView) {
                    val found = openSearchBottom(child, groupTop + child.top)
                    if (found >= 0) return found
                }
            }
            return -1
        }

        private fun titleStart(density: Float): Int {
            val rtl = rtl()
            titleView()?.let { return if (rtl) toolbar.width - it.right else it.left }
            for (i in 0 until toolbar.childCount) {
                val child = toolbar.getChildAt(i)
                if (child is ImageButton && !child.isGone && child.width > 0) {
                    val end = if (rtl) toolbar.width - child.left else child.right
                    return end + toolbar.titleMarginStart
                }
            }
            // An open search field takes the title and Back out of the toolbar: keep what they were.
            if (knownTitleStart >= 0) return knownTitleStart
            return (FALLBACK_TITLE_START_DP * density).toInt()
        }

        /** The width the toolbar's icon-sized actions take at the end, so the chip never covers one. */
        private fun endReserve(titleStart: Int, density: Float): Int {
            var reserve = 0
            for (i in 0 until toolbar.childCount) {
                val child = toolbar.getChildAt(i)
                if (child is ActionMenuView && !child.isGone && child.isNotEmpty() && child.width > 0) {
                    reserve = if (rtl()) child.right else toolbar.width - child.left
                }
            }
            if (reserve == 0) return 0
            val room = toolbar.width - titleStart - (MIN_CHIP_WIDTH_DP * density).toInt()
            return (reserve + (ACTIONS_GAP_DP * density).toInt()).coerceAtMost(room).coerceAtLeast(0)
        }

        /** The chip view's own height: the touch target, or 48 dp until it was measured. */
        private fun chipHeight(density: Float): Int = if (chip.height > 0) chip.height else (48 * density).toInt()

        /** The space between the chip view's top and the visible chip (the touch target's padding). */
        private fun chipInset(density: Float): Int {
            val bounds = (chip as? Chip)?.chipDrawable?.bounds
            if (bounds != null && !bounds.isEmpty && chip.height > 0) return bounds.top.coerceAtLeast(0)
            return ((chipHeight(density) - VISIBLE_CHIP_DP * density) / 2).toInt().coerceAtLeast(0)
        }
    }
}
