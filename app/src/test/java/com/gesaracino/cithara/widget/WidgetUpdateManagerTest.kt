package com.gesaracino.cithara.widget

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.graphics.Bitmap
import android.widget.FrameLayout
import android.widget.RemoteViews
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.bumptech.glide.request.target.CustomTarget
import com.gesaracino.cithara.R
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.clearInvocations
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

/**
 * The widget manager with a mocked [AppWidgetManager] (Robolectric's shadow has no partial
 * updates) and a recording cover loader instead of Glide.
 */
@RunWith(AndroidJUnit4::class)
class WidgetUpdateManagerTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private val mgr = mock<AppWidgetManager>()
    private val covers = mutableListOf<Pair<String, CustomTarget<Bitmap>>>()

    @Before
    fun setUp() {
        WidgetUpdateManager.resetForTest()
        WidgetUpdateManager.setManagerSourceForTest { mgr }
        WidgetUpdateManager.setCoverLoaderForTest { _, coverId, _, target -> covers += coverId to target }
        placed(1)
    }

    @After
    fun tearDown() = WidgetUpdateManager.resetForTest()

    private fun placed(vararg ids: Int) {
        whenever(mgr.getAppWidgetIds(any<ComponentName>())).thenReturn(ids)
    }

    private fun update(title: String, coverId: String?, position: Long = 10_000L, duration: Long = 180_000L) =
        WidgetUpdateManager.updateFromState(
            context, title, "Artist", "Album", coverId, true, false, 0, position, duration,
            "cithara://asset/song/s1", "cithara://asset/album/al1", "cithara://asset/artist/ar1",
        )

    private fun cover(index: Int) = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888).also { covers[index].second.onResourceReady(it, null) }

    private fun titleOf(rv: RemoteViews): String =
        rv.apply(context, FrameLayout(context)).findViewById<TextView>(R.id.title).text.toString()

    private fun pushed(count: Int): List<RemoteViews> {
        val captor = argumentCaptor<RemoteViews>()
        verify(mgr, times(count)).updateAppWidget(eq(1), captor.capture())
        return captor.allValues
    }

    @Test
    fun withNoWidgetTheCoverIsNeverRequested() {
        placed()

        update("Song", "cover-1")

        assertTrue(covers.isEmpty())
        verify(mgr, never()).updateAppWidget(any<Int>(), any<RemoteViews>())
        verify(mgr, never()).partiallyUpdateAppWidget(any<Int>(), any<RemoteViews>())
    }

    @Test
    fun aCoverThatArrivesAfterANewerUpdateIsDropped() {
        update("First", "cover-1")
        update("Second", "cover-2")
        assertEquals(listOf("cover-1", "cover-2"), covers.map { it.first })

        // The newer song's cover comes first, then the older one, late.
        cover(1)
        cover(0)

        val drawn = pushed(1)
        assertEquals("Second", titleOf(drawn.single()))
    }

    @Test
    fun aCoverThatFailsToLoadStillShowsTheTitle() {
        update("Song", "cover-1")
        verify(mgr, never()).updateAppWidget(any<Int>(), any<RemoteViews>())

        covers.single().second.onLoadFailed(null)

        assertEquals("Song", titleOf(pushed(1).single()))
    }

    @Test
    fun theTickIsAPartialUpdateAndNeverAFullOne() {
        update("Song", null)
        pushed(1)
        clearInvocations(mgr)

        WidgetUpdateManager.tick(context, 90_000L, 180_000L)

        val captor = argumentCaptor<RemoteViews>()
        verify(mgr).partiallyUpdateAppWidget(eq(1), captor.capture())
        verify(mgr, never()).updateAppWidget(any<Int>(), anyOrNull<RemoteViews>())
        val rv = captor.firstValue
        // The layout the widget was drawn with, or the system would take it for a new widget.
        assertEquals(R.layout.widget_layout_compact, rv.layoutId)
        val view = rv.apply(context, FrameLayout(context))
        assertEquals("1:30", view.findViewById<TextView>(R.id.time_elapsed).text.toString())
        assertEquals("3:00", view.findViewById<TextView>(R.id.time_total).text.toString())
    }

    @Test
    fun aWidgetNotYetDrawnInFullIsNotTicked() {
        // Placed, and a full update waits for its cover: nothing was drawn yet.
        update("Song", "cover-1")

        WidgetUpdateManager.tick(context, 90_000L, 180_000L)

        verify(mgr, never()).partiallyUpdateAppWidget(any<Int>(), any<RemoteViews>())

        // Once drawn, it ticks; a second widget not drawn yet still does not.
        cover(0)
        placed(1, 2)
        WidgetUpdateManager.tick(context, 90_000L, 180_000L)
        verify(mgr).partiallyUpdateAppWidget(eq(1), any<RemoteViews>())
        verify(mgr, never()).partiallyUpdateAppWidget(eq(2), any<RemoteViews>())
    }

    @Test
    fun addingTheFirstWidgetTellsTheService() {
        placed()
        val told = mutableListOf<Boolean>()
        WidgetUpdateManager.setWidgetsListener { told += it }
        assertEquals(false, WidgetUpdateManager.hasWidgets(context))

        placed(7)
        WidgetUpdateManager.refreshPresence(context)
        // A second widget changes nothing for the service.
        placed(7, 8)
        WidgetUpdateManager.refreshPresence(context)

        assertEquals(listOf(true), told)
        assertTrue(WidgetUpdateManager.hasWidgets(context))
    }

    @Test
    fun removingTheLastWidgetTellsTheService() {
        val told = mutableListOf<Boolean>()
        WidgetUpdateManager.setWidgetsListener { told += it }
        WidgetUpdateManager.refreshPresence(context)
        update("Song", null)
        clearInvocations(mgr)

        placed()
        WidgetUpdateManager.refreshPresence(context)
        WidgetUpdateManager.tick(context, 90_000L, 180_000L)

        assertEquals(listOf(true, false), told)
        // Nothing left to tick.
        verify(mgr, never()).partiallyUpdateAppWidget(any<Int>(), any<RemoteViews>())
    }
}
