package com.gesaracino.cithara.ui.settings

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.view.View
import android.view.ViewOutlineProvider
import androidx.preference.PreferenceGroup
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.color.MaterialColors
import com.gesaracino.cithara.R

/**
 * Draws the rows of a Settings list as rounded cards: outer corners (20dp) where a group of rows
 * starts and ends, small ones (6dp) between rows, a 2dp gap, and a 16dp margin on each side. A
 * group is the run of card rows between two headers.
 *
 * The card is painted behind the row, and the row is clipped to the same shape so the press
 * ripple stays inside the corners.
 */
class SettingsCardDecoration(
    context: Context,
    private val kindsOf: (RecyclerView) -> List<RowKind>,
) : RecyclerView.ItemDecoration() {
    private val density = context.resources.displayMetrics.density
    private val side = (SIDE_DP * density).toInt()
    private val gap = (GAP_DP * density).toInt()
    private val outer = OUTER_DP * density
    private val inner = INNER_DP * density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = MaterialColors.getColor(
            context, com.google.android.material.R.attr.colorSurfaceContainer, Color.TRANSPARENT
        )
    }
    private val path = Path()
    private val bounds = RectF()

    override fun getItemOffsets(outRect: Rect, view: View, parent: RecyclerView, state: RecyclerView.State) {
        outRect.left = side
        outRect.right = side
        val position = parent.getChildAdapterPosition(view)
        if (position != RecyclerView.NO_POSITION && kindsOf(parent).getOrNull(position) == RowKind.CARD) {
            outRect.bottom = gap
        }
    }

    override fun onDraw(canvas: Canvas, parent: RecyclerView, state: RecyclerView.State) {
        val kinds = kindsOf(parent)
        for (i in 0 until parent.childCount) {
            val child = parent.getChildAt(i)
            val position = parent.getChildAdapterPosition(child)
            if (position == RecyclerView.NO_POSITION) continue
            val corners = SettingsGrouping.corners(
                previous = kinds.getOrNull(position - 1),
                current = kinds.getOrNull(position) ?: RowKind.PLAIN,
                next = kinds.getOrNull(position + 1),
            )
            clip(child, corners)
            if (corners == null) continue

            bounds.set(
                child.left + child.translationX, child.top + child.translationY,
                child.right + child.translationX, child.bottom + child.translationY,
            )
            path.rewind()
            path.addRoundRect(bounds, radii(corners), Path.Direction.CW)
            paint.alpha = (child.alpha * 255).toInt()
            canvas.drawPath(path, paint)
        }
    }

    private fun radii(corners: CardCorners): FloatArray {
        val top = if (corners.roundTop) outer else inner
        val bottom = if (corners.roundBottom) outer else inner
        return floatArrayOf(top, top, top, top, bottom, bottom, bottom, bottom)
    }

    /** Clips a row to its card. Rows are recycled, so this runs on every draw but only acts on a change. */
    private fun clip(view: View, corners: CardCorners?) {
        val shape = when {
            corners == null -> 0
            else -> 1 + (if (corners.roundTop) 1 else 0) + (if (corners.roundBottom) 2 else 0)
        }
        if (view.getTag(R.id.settings_row_shape) == shape) return
        view.setTag(R.id.settings_row_shape, shape)
        if (corners == null) {
            view.outlineProvider = ViewOutlineProvider.BACKGROUND
            view.clipToOutline = false
            return
        }
        val radii = radii(corners)
        view.outlineProvider = object : ViewOutlineProvider() {
            // Outline.setPath needs Android 11; the convex one works everywhere and a card is convex.
            @Suppress("DEPRECATION")
            override fun getOutline(v: View, outline: Outline) {
                val shapePath = Path()
                shapePath.addRoundRect(RectF(0f, 0f, v.width.toFloat(), v.height.toFloat()), radii, Path.Direction.CW)
                outline.setConvexPath(shapePath)
            }
        }
        view.clipToOutline = true
    }

    companion object {
        private const val SIDE_DP = 16
        private const val GAP_DP = 2
        private const val OUTER_DP = 20
        private const val INNER_DP = 6

        /**
         * For the list of a preference screen: headers are categories, and the cards are the other
         * rows. The rows are the screen's visible preferences in the order the list shows them,
         * a nested screen being one row.
         */
        @JvmStatic
        fun forPreferences(context: Context, screen: () -> PreferenceGroup?): SettingsCardDecoration =
            SettingsCardDecoration(context) { SettingsRows.kinds(screen()) }
    }
}
