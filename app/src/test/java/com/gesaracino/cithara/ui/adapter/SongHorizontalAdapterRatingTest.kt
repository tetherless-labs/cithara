package com.gesaracino.cithara.ui.adapter

import android.app.Activity
import android.view.ContextThemeWrapper
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import androidx.core.content.edit
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.App
import com.gesaracino.cithara.R
import com.gesaracino.cithara.subsonic.models.Child
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.GraphicsMode

/**
 * REM-009 (F-008, F-009): with "Show item rating" on, a song row shows the phone's own rating row when there is one,
 * the list's value otherwise, and no stars at all for a rating of 0. The list-level payload path is driven through
 * [SongHorizontalAdapter.setSongRatings] and the extracted bind method (the AsyncListDiffer needs a background
 * thread, which a unit test cannot wait on reliably).
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SongHorizontalAdapterRatingTest {
    @Before
    fun settingOn() = setting(true)

    @After
    fun settingOff() = setting(false)

    private fun setting(on: Boolean) =
        App.getInstance().preferences.edit(commit = true) { putBoolean("rating_per_item", on) }

    private fun holder(adapter: SongHorizontalAdapter): SongHorizontalAdapter.ViewHolder {
        val activity = Robolectric.buildActivity(Activity::class.java).create().get().also { it.setTheme(R.style.AppTheme) }
        return adapter.onCreateViewHolder(FrameLayout(ContextThemeWrapper(activity, R.style.AppTheme)), 0)
    }

    private fun song(id: String, rating: Int?) = Child(id).apply { userRating = rating }

    private fun filled(holder: SongHorizontalAdapter.ViewHolder): Int {
        val item = holder.item
        val stars = listOf(item.oneStarIcon, item.twoStarIcon, item.threeStarIcon, item.fourStarIcon, item.fiveStarIcon)
        val star = androidx.appcompat.content.res.AppCompatResources.getDrawable(holder.itemView.context, R.drawable.ic_star)!!
        return stars.count { sameDrawable(it, star) }
    }

    private fun sameDrawable(view: ImageView, expected: android.graphics.drawable.Drawable): Boolean =
        shadowOf(view.drawable).createdFromResId == shadowOf(expected).createdFromResId

    // The resolution rule.

    @Test fun rowValueWinsOverTheList() =
        assertEquals(4, SongHorizontalAdapter.resolveRating(mapOf("s" to 4), "s", 2))

    @Test fun rowWithNullValueFallsBackToTheList() =
        assertEquals(3, SongHorizontalAdapter.resolveRating(mapOf("s" to null), "s", 3))

    @Test fun rowWithZeroAndListThreeShowsNothing() =
        assertNull(SongHorizontalAdapter.resolveRating(mapOf("s" to 0), "s", 3))

    @Test fun rowFourWinsOverListThree() =
        assertEquals(4, SongHorizontalAdapter.resolveRating(mapOf("s" to 4), "s", 3))

    @Test fun absentKeyKeepsTheListValue() =
        assertEquals(3, SongHorizontalAdapter.resolveRating(emptyMap(), "s", 3))

    @Test fun absentKeyAndListZeroShowsNothing() =
        assertNull(SongHorizontalAdapter.resolveRating(emptyMap(), "s", 0))

    @Test fun absentKeyAndNoListValueShowsNothing() =
        assertNull(SongHorizontalAdapter.resolveRating(emptyMap(), "s", null))

    // What observeSongRatings reports for a song whose only rating was refused: a row with a null rating.
    @Test fun refusedUnconfirmedRowReportsNullAndTheListValueShows() =
        assertEquals(3, SongHorizontalAdapter.resolveRating(mapOf("fresh" to null), "fresh", 3))

    @Test fun rowZeroShowsNothing() =
        assertNull(SongHorizontalAdapter.resolveRating(mapOf("s" to 0), "s", 5))

    // The bound row.

    @Test
    fun aRowUsesThePhonesRatingOverTheLists() {
        val adapter = SongHorizontalAdapter(null, null, false, false, null)
        val holder = holder(adapter)
        adapter.setSongRatings(mapOf("a" to 4))
        adapter.bindRating(holder, song("a", 2))
        assertEquals(View.VISIBLE, holder.item.ratingBarLayout.visibility)
        assertEquals(View.VISIBLE, holder.item.ratingIndicatorImageView.visibility)
        assertEquals(4, filled(holder))
    }

    @Test
    fun aRatingOfZeroShowsNoStars() {
        val adapter = SongHorizontalAdapter(null, null, false, false, null)
        val holder = holder(adapter)
        adapter.bindRating(holder, song("a", 0))
        assertEquals(View.GONE, holder.item.ratingBarLayout.visibility)
        assertEquals(View.GONE, holder.item.ratingIndicatorImageView.visibility)
    }

    @Test
    fun aReusedRowDropsTheStarsOfItsPreviousSong() {
        val adapter = SongHorizontalAdapter(null, null, false, false, null)
        val holder = holder(adapter)
        adapter.bindRating(holder, song("a", 5))
        assertEquals(View.VISIBLE, holder.item.ratingBarLayout.visibility)
        adapter.bindRating(holder, song("b", null))
        assertEquals(View.GONE, holder.item.ratingBarLayout.visibility)
    }

    @Test
    fun settingOffShowsNothing() {
        setting(false)
        val adapter = SongHorizontalAdapter(null, null, false, false, null)
        val holder = holder(adapter)
        adapter.setSongRatings(mapOf("a" to 4))
        adapter.bindRating(holder, song("a", 4))
        assertEquals(View.GONE, holder.item.ratingIndicatorImageView.visibility)
    }
}
