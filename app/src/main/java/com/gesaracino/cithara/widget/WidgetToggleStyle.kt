package com.gesaracino.cithara.widget

import android.content.Context
import android.widget.RemoteViews
import androidx.annotation.ColorRes
import androidx.annotation.DrawableRes
import androidx.core.content.ContextCompat
import com.gesaracino.cithara.R

/**
 * How the widget's shuffle and repeat buttons show that they are on: a filled pill behind the
 * icon, and an icon colour that stands out from the pill (at least 3:1, in light and dark). A tint
 * alone does not tell them apart for everyone, so the shape is what says "on"; off is the plain icon.
 */
object WidgetToggleStyle {
    /** The background drawable (0 for none) and the colour of the icon. */
    data class Look(@DrawableRes val background: Int, @ColorRes val icon: Int)

    @JvmStatic
    fun look(on: Boolean): Look =
        if (on) Look(R.drawable.widget_toggle_on, R.color.widget_toggle_on_icon)
        else Look(0, R.color.widget_icon_tint)

    @JvmStatic
    fun apply(context: Context, views: RemoteViews, viewId: Int, on: Boolean) {
        val look = look(on)
        views.setInt(viewId, "setBackgroundResource", look.background)
        views.setInt(viewId, "setColorFilter", ContextCompat.getColor(context, look.icon))
    }
}
