package com.gesaracino.cithara.ui.section

import android.content.Context
import androidx.annotation.ArrayRes
import androidx.annotation.ColorInt
import com.gesaracino.cithara.R
import java.util.Calendar

/**
 * The colour of the bar on the Flashback and Genre cards.
 *
 * - Flashback: the colour tells how far back a decade is, one step per decade from this one
 *   (blue now, sepia for six decades back and older). The step follows today's date, so the
 *   scale moves by itself when a new decade starts.
 * - Genres: a genre always gets the same colour, from its name, on Home, Library and the Genres
 *   page. Two genres can share one; that is accepted.
 *
 * The colours are in `res/values/card_colors.xml`, with dark ones in `values-night`.
 */
object CardColors {
    /** Steps of the Flashback scale; the last one also covers anything older. */
    const val AGE_STEPS = 7

    /** Colours genres are spread over. */
    const val GENRE_COLORS = 8

    /** The step of [decade] (a year, normally a decade's first) seen from [currentYear]: 0 = this decade. */
    @JvmStatic
    fun ageStep(decade: Int, currentYear: Int): Int {
        val thisDecade = Math.floorDiv(currentYear, 10) * 10
        val itsDecade = Math.floorDiv(decade, 10) * 10  // 1987 belongs to the 1980s
        val decadesBack = Math.floorDiv(thisDecade - itsDecade, 10)
        return decadesBack.coerceIn(0, AGE_STEPS - 1)
    }

    /** The colour slot of a genre: the same name always gives the same slot. */
    @JvmStatic
    fun genreSlot(name: String?): Int = Math.floorMod((name ?: "").hashCode(), GENRE_COLORS)

    @JvmStatic
    @ColorInt
    fun ageColor(context: Context, decade: Int): Int =
        colorAt(context, R.array.flashback_age_colors, ageStep(decade, Calendar.getInstance().get(Calendar.YEAR)))

    @JvmStatic
    @ColorInt
    fun genreColor(context: Context, name: String?): Int =
        colorAt(context, R.array.genre_colors, genreSlot(name))

    @ColorInt
    private fun colorAt(context: Context, @ArrayRes array: Int, index: Int): Int {
        val colors = context.resources.obtainTypedArray(array)
        try {
            return colors.getColor(index, 0)
        } finally {
            colors.recycle()
        }
    }
}
