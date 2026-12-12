package com.gesaracino.cithara.ui.adapter

import android.app.Activity
import android.content.Context
import android.view.ContextThemeWrapper
import android.widget.FrameLayout
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.R
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.annotation.GraphicsMode

/**
 * COR-24: a row recycled while its activity is destroyed (RecyclerView ends animations on
 * detach) must not call `Glide.with(destroyedActivity)`, which throws.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SongHorizontalAdapterRecycleTest {
    private fun holder(activity: Activity): SongHorizontalAdapter.ViewHolder {
        val themed = ContextThemeWrapper(activity, R.style.AppTheme)
        val adapter = SongHorizontalAdapter(null, null, false, false, null)
        return adapter.onCreateViewHolder(FrameLayout(themed), 0)
    }

    private fun newActivity() = Robolectric.buildActivity(Activity::class.java).create().get().also {
        it.setTheme(R.style.AppTheme)
    }

    @Test
    fun recyclingOnADestroyedActivityDoesNotThrow() {
        val controller = Robolectric.buildActivity(Activity::class.java).create()
        val activity = controller.get().also { it.setTheme(R.style.AppTheme) }
        val holder = holder(activity)
        controller.destroy()
        assertTrue(activity.isDestroyed)
        SongHorizontalAdapter(null, null, false, false, null).onViewRecycled(holder)
    }

    @Test
    fun recyclingOnALiveActivityDoesNotThrow() {
        val activity = newActivity()
        val holder = holder(activity)
        SongHorizontalAdapter(null, null, false, false, null).onViewRecycled(holder)
    }

    @Test
    fun theGuardUnwrapsContextWrappers() {
        val controller = Robolectric.buildActivity(Activity::class.java).create()
        val activity = controller.get()
        val wrapped: Context = ContextThemeWrapper(ContextThemeWrapper(activity, R.style.AppTheme), R.style.AppTheme)
        assertFalse(SongHorizontalAdapter.isActivityDestroyed(wrapped))
        controller.destroy()
        assertTrue(SongHorizontalAdapter.isActivityDestroyed(wrapped))
        assertFalse(SongHorizontalAdapter.isActivityDestroyed(ApplicationProvider.getApplicationContext<Context>()))
    }
}
