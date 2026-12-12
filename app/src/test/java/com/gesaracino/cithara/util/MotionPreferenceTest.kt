package com.gesaracino.cithara.util

import android.animation.ValueAnimator
import android.content.Context
import android.provider.Settings
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
class MotionPreferenceTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    @After
    fun restore() {
        setScale(1f)
        setAnimatorDurationScale(1f)
    }

    private fun setScale(scale: Float) {
        Settings.Global.putFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, scale)
    }

    /** ValueAnimator caches the scale for the process; the system updates it, the test does it. */
    private fun setAnimatorDurationScale(scale: Float) {
        ValueAnimator::class.java.getDeclaredMethod("setDurationScale", Float::class.javaPrimitiveType)
            .apply { isAccessible = true }
            .invoke(null, scale)
    }

    @Test
    fun aScaleOfZeroTurnsMotionOff() {
        assertFalse(MotionPreference.isEnabled(0f))
    }

    @Test
    fun anyOtherScaleKeepsMotionOn() {
        assertTrue(MotionPreference.isEnabled(1f))
        assertTrue(MotionPreference.isEnabled(0.5f))
        assertTrue(MotionPreference.isEnabled(10f))
    }

    @Test
    fun theScaleIsReadFromTheGlobalSetting() {
        setScale(0f)
        assertEquals(0f, MotionPreference.animatorDurationScale(context.contentResolver), 0f)
        setScale(2f)
        assertEquals(2f, MotionPreference.animatorDurationScale(context.contentResolver), 0f)
    }

    @Test
    fun aMissingSettingMeansAnimationsAreOn() {
        // Settings.Global.getFloat falls back to the default when the key is not stored.
        val resolver = context.contentResolver
        Settings.Global.putString(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, null)
        assertEquals(1f, MotionPreference.animatorDurationScale(resolver), 0f)
    }

    @Test
    @Config(sdk = [24])
    fun beforeApi26AnimationsFollowTheGlobalSetting() {
        setScale(1f)
        assertTrue(MotionPreference.animationsEnabled(context))
        setScale(0f)
        assertFalse(MotionPreference.animationsEnabled(context))
        setScale(0.5f)
        assertTrue(MotionPreference.animationsEnabled(context))
    }

    @Test
    @Config(sdk = [34])
    fun fromApi26AnimationsFollowTheAnimators() {
        setAnimatorDurationScale(1f)
        assertTrue(MotionPreference.animationsEnabled(context))
        setAnimatorDurationScale(0f)
        assertFalse(MotionPreference.animationsEnabled(context))
        setAnimatorDurationScale(1f)
        assertTrue(MotionPreference.animationsEnabled(context))
    }
}
