package com.gesaracino.cithara.widget

import android.app.Application
import android.content.Context
import android.content.Intent
import android.view.View
import android.widget.FrameLayout
import android.widget.RemoteViews
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.R
import com.gesaracino.cithara.ui.activity.MainActivity
import com.gesaracino.cithara.util.Constants
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

/**
 * What a tap on the widget does: the title and the cover open the app with the full player expanded
 * (the "now playing" intent of the media notification), the artist and the album texts keep opening
 * their own links, and without a song everything just opens the app.
 */
@RunWith(AndroidJUnit4::class)
class WidgetProviderClicksTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private val application: Application get() = ApplicationProvider.getApplicationContext()

    private val songLink = "cithara://asset/song/s1"
    private val albumLink = "cithara://asset/album/al1"
    private val artistLink = "cithara://asset/artist/ar1"

    private fun inflated(song: String?, album: String?, artist: String?): View {
        val rv = RemoteViews(context.packageName, R.layout.widget_layout_medium)
        WidgetProvider.attachIntents(context, rv, 0, song, album, artist)
        return rv.apply(context, FrameLayout(context))
    }

    /** Taps the view and returns the activity the tap started, the last one when a parent stack is started too. */
    private fun tap(root: View, id: Int): Intent {
        shadowOf(application).clearNextStartedActivities()
        root.findViewById<View>(id).performClick()
        val started = generateSequence { shadowOf(application).nextStartedActivity }.toList()
        return started.last()
    }

    @Test
    fun theNowPlayingIntentTargetsMainActivityWithTheNotificationAction() {
        val intent = WidgetProvider.buildNowPlayingIntent(context)
        assertEquals(Constants.ACTION_OPEN_NOW_PLAYING, intent.action)
        assertEquals(MainActivity::class.java.name, intent.component?.className)
        assertNull(intent.data)
    }

    @Test
    fun theTitleOpensThePlayerNotTheSongMenu() {
        val started = tap(inflated(songLink, albumLink, artistLink), R.id.title)
        assertEquals(Constants.ACTION_OPEN_NOW_PLAYING, started.action)
        assertNull(started.data)
    }

    @Test
    fun theCoverOpensThePlayerNotTheSongMenu() {
        val started = tap(inflated(songLink, albumLink, artistLink), R.id.album_art)
        assertEquals(Constants.ACTION_OPEN_NOW_PLAYING, started.action)
        assertNull(started.data)
    }

    @Test
    fun theArtistAndTheAlbumKeepTheirLinks() {
        val root = inflated(songLink, albumLink, artistLink)
        val artist = tap(root, R.id.subtitle)
        assertEquals(Intent.ACTION_VIEW, artist.action)
        assertEquals(artistLink, artist.dataString)
        val album = tap(root, R.id.album)
        assertEquals(Intent.ACTION_VIEW, album.action)
        assertEquals(albumLink, album.dataString)
    }

    @Test
    fun withoutASongTheTitleJustOpensTheApp() {
        val started = tap(inflated(null, null, null), R.id.title)
        assertNotNull(started.component)
        assertNull(started.action)
        assertNull(started.data)
    }
}
