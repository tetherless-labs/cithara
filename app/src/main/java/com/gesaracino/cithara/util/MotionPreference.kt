package com.gesaracino.cithara.util

import android.animation.ValueAnimator
import android.content.ContentResolver
import android.content.Context
import android.os.Build
import android.provider.Settings

/**
 * Whether decorative motion may run. The system switches it off with "Remove animations" or by
 * setting the animator duration scale to 0 in the developer options; anything that moves only for
 * show, such as a slow zoom on a cover, should check this and stay still when it is off.
 */
object MotionPreference {
    @JvmStatic
    fun animationsEnabled(context: Context): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            ValueAnimator.areAnimatorsEnabled()
        } else {
            isEnabled(animatorDurationScale(context.contentResolver))
        }

    /** The animator duration scale; 1 when the setting is missing. */
    internal fun animatorDurationScale(resolver: ContentResolver): Float =
        Settings.Global.getFloat(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)

    /** Animations are off only when the scale is exactly 0. */
    internal fun isEnabled(durationScale: Float): Boolean = durationScale != 0f
}
