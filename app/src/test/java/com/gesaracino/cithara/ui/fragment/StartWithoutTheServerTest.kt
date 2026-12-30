package com.gesaracino.cithara.ui.fragment

import android.database.sqlite.SQLiteDatabase
import android.os.Bundle
import android.widget.TextView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.viewpager2.widget.ViewPager2
import com.gesaracino.cithara.App
import com.gesaracino.cithara.R
import com.gesaracino.cithara.library.LibraryGraph
import com.gesaracino.cithara.subsonic.RetrofitClient
import com.gesaracino.cithara.subsonic.models.AlbumID3
import com.gesaracino.cithara.subsonic.models.ArtistID3
import com.gesaracino.cithara.subsonic.models.MusicFolder
import com.gesaracino.cithara.subsonic.models.Playlist
import com.gesaracino.cithara.testutil.network.OfflineModeState
import com.gesaracino.cithara.testutil.forgetOutstandingPings
import com.gesaracino.cithara.testutil.subsonic.HttpCacheOwner
import com.gesaracino.cithara.ui.activity.MainActivity
import com.gesaracino.cithara.util.Constants
import okhttp3.ExperimentalOkHttpApi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.shadows.ShadowChoreographer
import java.io.File

/**
 * The app starts without the server. What was read earlier is in the database file and in the HTTP cache on disk; the
 * window, its view models, the API clients and the HTTP cache are then closed and opened anew, and the main pages are
 * visited.
 *
 * What this cannot show: a real end of the process on a device. The objects that live as long as the process stay, the
 * library's and its database connection among them, so the database file is not opened again: it is only read a second
 * time, over a connection of its own.
 */
@OptIn(ExperimentalOkHttpApi::class)
@RunWith(AndroidJUnit4::class)
class StartWithoutTheServerTest : RealScreenTest() {
    /** A page: how the user gets there, and what it shows of the saved content. */
    private class Page(val name: String, val fragment: String, val shows: List<String>, val go: () -> Unit)

    private fun destination(id: Int, arguments: Bundle.() -> Unit = {}): () -> Unit =
        { activity.navController.navigate(id, Bundle().apply(arguments)) }

    private fun homePage(page: Int): () -> Unit = {
        activity.navController.navigate(R.id.homeFragment)
        quiet()
        fragment("HomeFragment").requireView().findViewById<ViewPager2>(R.id.homeViewPager).setCurrentItem(page, false)
    }

    private fun pages() = listOf(
        Page("Home", "HomeTabMusicFragment", listOf("List", "Song", "Album"), homePage(0)),
        Page("Podcast tab", "HomeTabPodcastFragment", listOf("Show", "Episode"), homePage(1)),
        Page("Library", "LibraryFragment", listOf("Album", "Artist", "Rock", "List"), destination(R.id.libraryFragment)),
        Page("Album page", "AlbumPageFragment", listOf("Song"), destination(R.id.albumPageFragment) {
            putParcelable(Constants.ALBUM_OBJECT, AlbumID3(id = "al1", name = "Album"))
        }),
        Page("Artist page", "ArtistPageFragment", listOf("Album", "Song"), destination(R.id.artistPageFragment) {
            putParcelable(Constants.ARTIST_OBJECT, ArtistID3(id = "ar1", name = "Artist"))
        }),
        Page("Playlist page", "PlaylistPageFragment", listOf("Song"), destination(R.id.playlistPageFragment) {
            putParcelable(Constants.PLAYLIST_OBJECT, Playlist("p1", "List"))
        }),
        Page("Folder index", "IndexFragment", listOf("Artist"), destination(R.id.indexFragment) {
            putParcelable(Constants.MUSIC_FOLDER_OBJECT, MusicFolder("1", "Music"))
        }),
        Page("Folder", "DirectoryFragment", listOf("Song"), destination(R.id.directoryFragment) {
            putString(Constants.MUSIC_DIRECTORY_ID, "d1")
        }),
    )

    private fun fragment(name: String) = all(activity.supportFragmentManager).single { it.javaClass.simpleName == name }

    private fun texts(fragment: String) = views(fragment(fragment).requireView()).filterIsInstance<TextView>()
        .filter { it.isShown }.map { it.text.toString() }

    private fun assertShowsTheSavedContent(page: Page, case: String) {
        page.go()
        quiet()
        // Room delivers on its own threads, which [quiet] does not see: the page is waited for, then asserted.
        runCatching {
            server.await("the content of ${page.name}") { after(100); page.shows.all { SAVED + it in texts(page.fragment) } }
        }
        val texts = texts(page.fragment)
        page.shows.forEach { assertTrue("$case, ${page.name}: '$SAVED$it' is shown: $texts", SAVED + it in texts) }
    }

    /** As on Android, every client of the screens calls back on the main thread; see [answerOnTheMainThread]. */
    private fun everyClientAnswersOnTheMainThread() =
        servicesOf(App.getSubsonicClientInstance(false)).forEach { (api, field) -> answerOnTheMainThread(api, field) }

    /** The first run of the app: every page is read from the server, and then everything that it had open is closed. */
    private fun readEverythingAndClose() {
        server.mark = SAVED
        everyClientAnswersOnTheMainThread()
        start()
        pages().forEach { assertShowsTheSavedContent(it, "with the server") }

        ShadowChoreographer.setPaused(framesPausedBefore)
        controller!!.pause().stop().destroy()
        controller = null
        quiet()
        HttpCacheOwner.endProcess()
        assertTrue("no HTTP cache is open", RetrofitClient.openCaches.isEmpty())
        assertTrue("the HTTP cache is on disk", File(App.getContext().cacheDir, "journal").length() > 0)
        App.refreshSubsonicClient()
        everyClientAnswersOnTheMainThread()
        forgetOutstandingPings()
        // As a new process has it: nothing is known yet about the server.
        OfflineModeState().forgetServer()

        listOf("library_album", "library_artist", "playlist").forEach {
            assertTrue("the database file holds the saved rows of $it", savedInTheFile(it) > 0)
        }
    }

    private fun savedInTheFile(table: String): Int {
        val path = LibraryGraph.database.openHelper.writableDatabase.path!!
        return SQLiteDatabase.openDatabase(path, null, SQLiteDatabase.OPEN_READONLY).use { file ->
            file.rawQuery(
                "SELECT COUNT(*) FROM $table WHERE server_id = ? AND name LIKE ?",
                arrayOf(subsonic.serverId, "$SAVED%"),
            ).use { it.moveToFirst(); it.getInt(0) }
        }
    }

    private fun startAgainAndVisit(case: String) {
        controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        quiet()
        pages().forEach { assertShowsTheSavedContent(it, case) }
    }

    @Test
    fun withoutANetworkTheMainPagesShowWhatWasSaved() {
        readEverythingAndClose()
        deviceNetwork(false)
        server.forget()

        startAgainAndVisit("without a network")

        // The check whether the server is there reads no content.
        assertEquals("nothing was read", emptyList<String>(), server.requests().filter { it != "ping" })
    }

    @Test
    fun withTheServerAwayTheMainPagesShowWhatWasSaved() {
        readEverythingAndClose()
        server.refuseConnections()

        startAgainAndVisit("with the server away")
    }

    private companion object {
        const val SAVED = "Saved "
    }
}
