package com.gesaracino.cithara.ui.section

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** What each [SectionState] puts on a whole list screen. Runs on the JVM with Robolectric (for the texts). */
@RunWith(AndroidJUnit4::class)
class ScreenViewsTest {
    private fun plan(state: SectionState) = ScreenViews.plan(state)

    @Test
    fun dataShowsOnlyTheList() {
        assertEquals(ScreenViews.Plan(true, 0, 0), plan(SectionState.DATA))
    }

    @Test
    fun hiddenOrAnEmptyAnswerWithoutALineKeepsTodaysAppearance() {
        assertEquals(ScreenViews.Plan(true, 0, 0), plan(SectionState.HIDDEN))
        assertEquals(ScreenViews.Plan(true, 0, 0), plan(SectionState.EMPTY))
    }

    @Test
    fun loadingHidesTheListAndSaysLoading() {
        assertEquals(ScreenViews.Plan(false, R.string.section_loading, 0), plan(SectionState.LOADING))
    }

    @Test
    fun aScreenThatOwnsItsProgressKeepsTodaysLoadingAppearance() {
        assertEquals(ScreenViews.Plan(true, 0, 0), ScreenViews.plan(SectionState.LOADING, 0, ownsLoading = true))
        // The flag changes nothing else.
        SectionState.values().filter { it != SectionState.LOADING }.forEach { state ->
            assertEquals(state.name, plan(state), ScreenViews.plan(state, 0, ownsLoading = true))
        }
    }

    @Test
    fun savedOnlyKeepsTheListAndAddsItsOwnTopNotice() {
        assertEquals(ScreenViews.Plan(true, 0, R.string.section_saved_only), plan(SectionState.DATA_SAVED_ONLY))
    }

    @Test
    fun loadingOnARealScreenShowsLoadingInTheCentredMessageAndHidesTheList() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val list = android.view.View(context)
        val emptyState = android.view.View(context).apply { visibility = android.view.View.GONE }
        val message = android.widget.TextView(context).apply { visibility = android.view.View.GONE }
        val notice = android.widget.TextView(context).apply { visibility = android.view.View.GONE }

        ScreenViews.apply(SectionState.LOADING, list, emptyState, message, notice)
        assertEquals(android.view.View.GONE, list.visibility)
        assertEquals(android.view.View.VISIBLE, emptyState.visibility)
        assertEquals("Loading…", message.text.toString())

        ScreenViews.apply(SectionState.DATA_SAVED_ONLY, list, emptyState, message, notice)
        assertEquals(android.view.View.VISIBLE, list.visibility)
        assertEquals(android.view.View.VISIBLE, notice.visibility)
        assertEquals("Showing what's saved on this phone", notice.text.toString())

        // A screen with its own progress keeps the list while loading.
        ScreenViews.apply(SectionState.LOADING, list, emptyState, message, notice, 0, true)
        assertEquals(android.view.View.VISIBLE, list.visibility)
        assertEquals(android.view.View.GONE, emptyState.visibility)
    }

    @Test
    fun dataThatCouldNotBeRefreshedKeepsTheListAndAddsTheTopNotice() {
        assertEquals(ScreenViews.Plan(true, 0, R.string.section_update_failed), plan(SectionState.DATA_WITH_NOTICE))
    }

    @Test
    fun noDataOfflineIsACentredNotAvailableOfflineMessage() {
        assertEquals(
            ScreenViews.Plan(false, R.string.section_offline_nothing_saved, 0),
            plan(SectionState.UNAVAILABLE_OFFLINE),
        )
    }

    @Test
    fun theOfflineMessageIsOneShortLine() {
        val context = ApplicationProvider.getApplicationContext<Context>()

        assertEquals("You're offline, and nothing is saved on your device yet", context.getString(R.string.section_offline_nothing_saved))
    }

    @Test
    fun theEmptyStateOfAWholeScreenFollowsItsLine() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val list = android.view.View(context)
        val emptyState = android.view.View(context).apply { visibility = android.view.View.GONE }
        val message = android.widget.TextView(context).apply { visibility = android.view.View.GONE }
        val notice = android.widget.TextView(context).apply { visibility = android.view.View.GONE }

        ScreenViews.apply(SectionState.UNAVAILABLE_OFFLINE, list, emptyState, message, notice)
        assertEquals(android.view.View.GONE, list.visibility)
        assertEquals(android.view.View.VISIBLE, emptyState.visibility)
        assertEquals("You're offline, and nothing is saved on your device yet", message.text.toString())

        ScreenViews.apply(SectionState.DATA, list, emptyState, message, notice)
        assertEquals(android.view.View.VISIBLE, list.visibility)
        assertEquals(android.view.View.GONE, emptyState.visibility)
    }

    @Test
    fun noDataAfterAFailedLoadIsACentredCouldntUpdateMessage() {
        assertEquals(ScreenViews.Plan(false, R.string.section_update_failed, 0), plan(SectionState.NOTICE_ONLY))
    }

    // ---- a screen with its own line for an empty answer (the Playlists screen)

    @Test
    fun anEmptyAnswerOnAScreenWithAnEmptyLineShowsTheLineInsteadOfTheList() {
        assertEquals(
            ScreenViews.Plan(false, R.string.playlist_catalogue_empty, 0),
            ScreenViews.plan(SectionState.EMPTY, R.string.playlist_catalogue_empty),
        )
    }

    @Test
    fun theEmptyLineChangesOnlyTheEmptyAnswer() {
        SectionState.values().filter { it != SectionState.EMPTY }.forEach { state ->
            assertEquals(state.name, plan(state), ScreenViews.plan(state, R.string.playlist_catalogue_empty))
        }
    }

    @Test
    fun thePlaylistsScreenWithNoPlaylistsShowsTheEmptyStateWithItsLine() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val list = android.view.View(context)
        val emptyState = android.view.View(context).apply { visibility = android.view.View.GONE }
        val message = android.widget.TextView(context).apply { visibility = android.view.View.GONE }
        val notice = android.widget.TextView(context).apply { visibility = android.view.View.GONE }

        ScreenViews.apply(SectionState.EMPTY, list, emptyState, message, notice, R.string.playlist_catalogue_empty)
        assertEquals(android.view.View.GONE, list.visibility)
        assertEquals(android.view.View.VISIBLE, emptyState.visibility)
        assertEquals("No playlists yet. To make one, tap Add to playlist on a song.", message.text.toString())

        // The first playlist arrives: back to the list.
        ScreenViews.apply(SectionState.DATA, list, emptyState, message, notice, R.string.playlist_catalogue_empty)
        assertEquals(android.view.View.VISIBLE, list.visibility)
        assertEquals(android.view.View.GONE, emptyState.visibility)
    }

    @Test
    fun withoutAnEmptyLineAnEmptyAnswerStillKeepsTheList() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val list = android.view.View(context)
        val emptyState = android.view.View(context).apply { visibility = android.view.View.GONE }
        val message = android.widget.TextView(context).apply { visibility = android.view.View.GONE }
        val notice = android.widget.TextView(context).apply { visibility = android.view.View.GONE }

        ScreenViews.apply(SectionState.EMPTY, list, emptyState, message, notice)
        assertEquals(android.view.View.VISIBLE, list.visibility)
        assertEquals(android.view.View.GONE, emptyState.visibility)
    }

    @Test
    fun everyScreenViewsCallerProvidesItsEmptyLineOrOwnsTheEmptyState() {
        val repository = listOf(File("."), File("app")).first { File(it, "src/main/java").isDirectory }
        val ui = File(repository, "src/main/java/com/gesaracino/cithara/ui")
        val expectedLines = mapOf(
            "fragment/AlbumCatalogueFragment.java" to "R.string.section_empty",
            "fragment/AlbumListPageFragment.java" to "R.string.section_empty",
            "fragment/AlbumPageFragment.java" to "R.string.section_empty",
            "fragment/ArtistCatalogueFragment.java" to "R.string.section_empty",
            "fragment/ArtistListPageFragment.java" to "R.string.section_empty",
            "fragment/DirectoryFragment.java" to "R.string.section_empty",
            "fragment/FilterFragment.java" to "R.string.section_empty",
            "fragment/GenreCatalogueFragment.java" to "R.string.section_empty",
            "fragment/IndexFragment.java" to "R.string.section_empty",
            "fragment/PlaylistCatalogueFragment.java" to "R.string.playlist_catalogue_empty",
            "fragment/PodcastChannelCatalogueFragment.java" to "R.string.podcast_info_empty_title",
            "fragment/PodcastChannelPageFragment.java" to "R.string.podcast_channel_page_title_no_episode_available",
            "fragment/PlaylistPageFragment.java" to "R.string.playlist_page_empty",
            "fragment/SongListPageFragment.java" to "R.string.section_empty",
            "offline/PendingChangesFragment.kt" to "R.string.pending_changes_empty",
        )
        val files = ui.walkTopDown().filter {
            it.isFile && it.extension in setOf("java", "kt") && it.name != "ScreenViews.kt"
        }
        val calls = files.flatMap { file ->
            Regex("ScreenViews\\.apply\\(([^)]*)\\)").findAll(file.readText())
                .map { file.relativeTo(ui).invariantSeparatorsPath to it.groupValues[1] }
        }.toList()
        val radioPath = "section/RadioTabViews.kt"

        assertEquals((expectedLines.keys + radioPath).toSet(), calls.map { it.first }.toSet())
        expectedLines.forEach { (path, emptyLine) ->
            val screenCalls = calls.filter { it.first == path }
            assertEquals("$path has one ScreenViews call", 1, screenCalls.size)
            assertTrue("$path supplies $emptyLine", screenCalls.single().second.contains(emptyLine))
        }

        val radio = File(ui, radioPath).readText()
        assertTrue("Radio keeps its purpose-built empty state", radio.contains("val empty = state == SectionState.EMPTY"))
        assertTrue("Radio shows its own empty-stations view", radio.contains("setVisible(emptyStations, empty)"))
        assertTrue("Radio does not replace its custom empty state with a generic empty line",
            !calls.single { it.first == radioPath }.second.contains("R.string.section_empty"))
    }
}
