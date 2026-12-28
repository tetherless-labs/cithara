package com.gesaracino.cithara.ui.fragment

import android.content.Context
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.R
import com.gesaracino.cithara.ui.section.ScreenViews
import com.gesaracino.cithara.ui.section.SectionState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.File

/**
 * The Albums and Artists screens (Library, See all) are on the section rule like Genres and
 * Playlists (OFM-1): the views `ScreenViews` needs, what each state shows in them (English and
 * Italian), and that the fragments use them and no longer a status line of their own.
 */
@RunWith(AndroidJUnit4::class)
class CatalogueScreensSectionRuleTest {
    private val context: Context =
        ContextThemeWrapper(ApplicationProvider.getApplicationContext<Context>(), R.style.AppTheme)

    private class Screen(
        val name: String,
        val layout: Int,
        val list: Int,
        val emptyLayout: Int,
        val message: Int,
        val notice: Int,
        val fragment: String,
    )

    private val screens = listOf(
        Screen("Albums", R.layout.fragment_album_catalogue, R.id.album_catalogue_recycler_view,
            R.id.album_catalogue_empty_layout, R.id.album_catalogue_empty_text_view,
            R.id.album_catalogue_notice_text_view, "AlbumCatalogueFragment.java"),
        Screen("Artists", R.layout.fragment_artist_catalogue, R.id.artist_catalogue_recycler_view,
            R.id.artist_catalogue_empty_layout, R.id.artist_catalogue_empty_text_view,
            R.id.artist_catalogue_notice_text_view, "ArtistCatalogueFragment.java"),
    )

    private class Views(val root: View, val screen: Screen) {
        val list: View = root.findViewById(screen.list)
        val emptyLayout: View = root.findViewById(screen.emptyLayout)
        val message: TextView = root.findViewById(screen.message)
        val notice: TextView = root.findViewById(screen.notice)

        /** What the fragment does with the state. */
        fun apply(state: SectionState) =
            ScreenViews.apply(state, list, emptyLayout, message, notice, R.string.section_empty, ownsLoading)

        /** The Albums catalogue has its own progress view; the others say "Loading…". */
        val ownsLoading = screen.name == "Albums"
    }

    private fun views(screen: Screen) =
        Views(LayoutInflater.from(context).inflate(screen.layout, FrameLayout(context), false), screen)

    private fun isInside(view: View, ancestor: View): Boolean {
        var parent = view.parent
        while (parent != null) {
            if (parent === ancestor) return true
            parent = (parent as? View)?.parent
        }
        return false
    }

    @Test
    fun theViewsScreenViewsNeedAreThereAndStartHidden() {
        for (screen in screens) {
            val v = views(screen)
            assertEquals(screen.name, View.GONE, v.notice.visibility)
            assertEquals(screen.name, View.GONE, v.emptyLayout.visibility)
            assertEquals(screen.name, View.VISIBLE, v.list.visibility)
            assertTrue(screen.name, v.message.parent === v.emptyLayout)
            assertTrue("${screen.name}: the notice is above the list", (v.root as ViewGroup).indexOfChild(v.notice) >= 0)
        }
    }

    @Test
    fun theOldStatusLineIsGone() {
        for (screen in screens) {
            val root = views(screen).root
            val names = listOf("album_catalogue_status_text_view", "artist_catalogue_status_text_view")
            for (name in names) {
                assertEquals(screen.name, 0, context.resources.getIdentifier(name, "id", context.packageName))
            }
            assertTrue(root is ViewGroup)
        }
        for (name in listOf("album_catalogue_status_auth_failed", "album_catalogue_status_refresh_failed",
            "album_catalogue_status_refresh_failed_no_time", "artist_catalogue_status_auth_failed",
            "artist_catalogue_status_refresh_failed", "artist_catalogue_status_refresh_failed_no_time")) {
            assertEquals(name, 0, context.resources.getIdentifier(name, "string", context.packageName))
        }
    }

    @Test
    fun everyStateShowsTheRightViewsAndTexts() {
        for (screen in screens) {
            val v = views(screen)
            val where = screen.name

            // Saved list.
            v.apply(SectionState.DATA)
            assertEquals(where, View.VISIBLE, v.list.visibility)
            assertEquals(where, View.GONE, v.notice.visibility)
            assertEquals(where, View.GONE, v.emptyLayout.visibility)

            // Saved list, online, the last refresh failed: the list and "Couldn't update".
            v.apply(SectionState.DATA_WITH_NOTICE)
            assertEquals(where, View.VISIBLE, v.list.visibility)
            assertEquals(where, View.VISIBLE, v.notice.visibility)
            assertEquals(where, "Couldn't update", v.notice.text.toString())
            assertEquals(where, View.GONE, v.emptyLayout.visibility)

            // Nothing saved, offline.
            v.apply(SectionState.UNAVAILABLE_OFFLINE)
            assertEquals(where, View.GONE, v.list.visibility)
            assertEquals(where, View.VISIBLE, v.emptyLayout.visibility)
            assertEquals(where, "You're offline, and nothing is saved on your device yet", v.message.text.toString())

            // Nothing saved, online, the load failed.
            v.apply(SectionState.NOTICE_ONLY)
            assertEquals(where, View.GONE, v.list.visibility)
            assertEquals(where, View.VISIBLE, v.emptyLayout.visibility)
            assertEquals(where, "Couldn't update", v.message.text.toString())

            // The server answered with none.
            v.apply(SectionState.EMPTY)
            assertEquals(where, View.GONE, v.list.visibility)
            assertEquals(where, View.VISIBLE, v.emptyLayout.visibility)
            assertEquals(where, "No content", v.message.text.toString())

            // Loading: "Loading…", or for the Albums catalogue its own progress view and no message.
            v.apply(SectionState.LOADING)
            if (v.ownsLoading) {
                assertEquals(where, View.VISIBLE, v.list.visibility)
                assertEquals(where, View.GONE, v.emptyLayout.visibility)
            } else {
                assertEquals(where, View.GONE, v.list.visibility)
                assertEquals(where, View.VISIBLE, v.emptyLayout.visibility)
                assertEquals(where, "Loading…", v.message.text.toString())
            }
            assertEquals(where, View.GONE, v.notice.visibility)
        }
    }

    @Test @Config(qualifiers = "it")
    fun theTextsAreInItalianToo() {
        for (screen in screens) {
            val v = views(screen)
            v.apply(SectionState.UNAVAILABLE_OFFLINE)
            assertEquals("Sei offline e sul dispositivo non è ancora salvato nulla", v.message.text.toString())
            v.apply(SectionState.NOTICE_ONLY)
            assertEquals("Impossibile aggiornare", v.message.text.toString())
            v.apply(SectionState.EMPTY)
            assertEquals("Nessun contenuto", v.message.text.toString())
            v.apply(SectionState.DATA_WITH_NOTICE)
            assertEquals("Impossibile aggiornare", v.notice.text.toString())
        }
    }

    @Test
    fun theLayoutsPreviewTheNewMessageAndTheNotice() {
        for (screen in screens) {
            val v = views(screen)
            assertEquals(screen.name, context.getString(R.string.section_offline_nothing_saved), v.message.text.toString())
            assertEquals(screen.name, context.getString(R.string.section_update_failed), v.notice.text.toString())
        }
    }

    @Test
    fun theFragmentsApplyTheViewModelStateAndKeepTheirOtherBehaviour() {
        val root = listOf(".", "app").map { File(it) }.first { File(it, "src/main/java").isDirectory }
        for (screen in screens) {
            val text = File(root, "src/main/java/com/gesaracino/cithara/ui/fragment/${screen.fragment}").readText()
            val kind = screen.name.removeSuffix("s").lowercase()

            assertTrue("${screen.name} applies ScreenViews to the state",
                Regex("""\.getState\(\)\.observe\([^;]*?ScreenViews\.apply\(state,[^;]*?R\.string\.section_empty(,\s*true)?\)""", RegexOption.DOT_MATCHES_ALL)
                    .containsMatchIn(text))
            assertFalse("${screen.name} has no status line", text.contains("getCatalogueStatus"))
            assertFalse(text.contains("CatalogueStatus"))
            assertFalse(text.contains("getShowOfflineEmpty"))
            assertFalse(text.contains("DateUtils"))
            // Kept: pull to refresh, the sort button and the search filter.
            // The pull is connected through the one shared entry, with this screen's own view and controller.
            assertTrue("${screen.name} keeps pull to refresh", Regex(
                """PullBinding\.bind\(this,\s*bind\.${kind}CatalogueSwipeRefresh,\s*${kind}CatalogueViewModel\.getPull\(\)""")
                .containsMatchIn(text))
            assertTrue(text.contains("getSwipeRefreshing()"))
            assertTrue(text.contains("${kind}ListSortImageView"))
            assertTrue(text.contains("getFilter()") || text.contains("filter${screen.name}("))
        }
        val artists = File(root, "src/main/java/com/gesaracino/cithara/ui/fragment/ArtistCatalogueFragment.java").readText()
        assertTrue("the Artists screen still reloads when the app is back online", artists.contains("::onReconnects"))
    }
}
