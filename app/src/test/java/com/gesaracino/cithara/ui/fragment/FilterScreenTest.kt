package com.gesaracino.cithara.ui.fragment

import android.content.Context
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.R
import com.gesaracino.cithara.ui.section.ScreenViews
import com.gesaracino.cithara.ui.section.SectionState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * The genre filter on the shared screen code (AOS-6): the views `ScreenViews` needs (a line over the
 * chips and a message instead of them), what each state shows on the real layout, and, as source,
 * that the fragment applies the state and shows its loading bar only while the state is loading, so
 * the bar can never stay on once the request has an outcome (or the app is offline).
 */
@RunWith(AndroidJUnit4::class)
class FilterScreenTest {
    private val context: Context =
        ContextThemeWrapper(ApplicationProvider.getApplicationContext<Context>(), R.style.AppTheme)

    private class Filter(val root: View) {
        val chips: View = root.findViewById(R.id.filter_container)
        val emptyLayout: View = root.findViewById(R.id.filter_empty_layout)
        val message: TextView = root.findViewById(R.id.filter_message_text_view)
        val notice: TextView = root.findViewById(R.id.filter_notice_text_view)
        val loading: View = root.findViewById(R.id.loading_progress_bar)
    }

    private fun filter() = Filter(
        LayoutInflater.from(context).inflate(R.layout.fragment_filter, FrameLayout(context), false),
    )

    private fun Filter.apply(state: SectionState) =
        ScreenViews.apply(state, chips, emptyLayout, message, notice, R.string.section_empty)

    private fun text(view: TextView) = view.text.toString()

    @Test
    fun theViewsScreenViewsNeedAreThereAndTheMessageStartsHidden() {
        val filter = filter()

        assertEquals(View.GONE, filter.notice.visibility)
        assertEquals(View.GONE, filter.emptyLayout.visibility)
        assertEquals(View.VISIBLE, filter.chips.visibility)
        assertTrue("the message is inside its layout", filter.message.parent === filter.emptyLayout)
    }

    @Test
    fun savedGenresShowTheChipsAndNoMessage() {
        val filter = filter()
        filter.apply(SectionState.DATA)

        assertEquals(View.VISIBLE, filter.chips.visibility)
        assertEquals(View.GONE, filter.emptyLayout.visibility)
        assertEquals(View.GONE, filter.notice.visibility)
    }

    @Test
    fun savedGenresThatCouldNotBeRefreshedShowTheChipsUnderTheNotice() {
        val filter = filter()
        filter.apply(SectionState.DATA_WITH_NOTICE)

        assertEquals(View.VISIBLE, filter.chips.visibility)
        assertEquals(context.getString(R.string.section_update_failed), text(filter.notice))
        assertEquals(View.VISIBLE, filter.notice.visibility)
    }

    @Test
    fun nothingSavedOfflineIsTheNotAvailableOfflineMessage() {
        val filter = filter()
        filter.apply(SectionState.UNAVAILABLE_OFFLINE)

        assertEquals(View.GONE, filter.chips.visibility)
        assertEquals(View.VISIBLE, filter.emptyLayout.visibility)
        assertEquals(context.getString(R.string.section_offline_nothing_saved), text(filter.message))
    }

    @Test
    fun nothingSavedAndAFailedRequestIsTheCouldntUpdateMessage() {
        val filter = filter()
        filter.apply(SectionState.NOTICE_ONLY)

        assertEquals(View.GONE, filter.chips.visibility)
        assertEquals(context.getString(R.string.section_update_failed), text(filter.message))
    }

    @Test
    fun anAnswerWithNoGenresIsNoContent() {
        val filter = filter()
        filter.apply(SectionState.EMPTY)

        assertEquals(View.GONE, filter.chips.visibility)
        assertEquals(View.VISIBLE, filter.emptyLayout.visibility)
        assertEquals(context.getString(R.string.section_empty), text(filter.message))
    }

    // ---- the fragment, as source

    private val root: File = listOf(".", "app").map { File(it) }.first { File(it, "src/main/java").isDirectory }
    private val source = File(root, "src/main/java/com/gesaracino/cithara/ui/fragment/FilterFragment.java").readText()

    @Test
    fun theFragmentAppliesTheStateThroughScreenViewsAndTheLoadingBarFollowsTheLoadingState() {
        assertTrue(
            Regex(
                """getState\(\)\.observe\(.*?ScreenViews\.apply\(state,\s*bind\.filterContainer,\s*bind\.filterEmptyLayout,\s*bind\.filterMessageTextView,\s*bind\.filterNoticeTextView""",
                RegexOption.DOT_MATCHES_ALL,
            ).containsMatchIn(source),
        )
        assertTrue(source.contains("bind.loadingProgressBar.setVisibility(state == SectionState.LOADING ? View.VISIBLE : View.GONE)"))
        // Nothing else turns the bar off or on: it is never left on by a missing answer.
        assertEquals(1, Regex("""loadingProgressBar\.setVisibility""").findAll(source).count())
    }

    @Test
    fun theFragmentObservesTheViewModelsSavedCatalogueAndNeverCallsARepositoryEndpoint() {
        assertTrue(source.contains("filterViewModel.getState().observe(getViewLifecycleOwner()"))
        assertTrue(source.contains("filterViewModel.getGenreList().observe(getViewLifecycleOwner()"))
        assertTrue(!source.contains("getGenres("))
        val viewModel = File(root, "src/main/java/com/gesaracino/cithara/viewmodel/FilterViewModel.java").readText()
        assertTrue(viewModel.contains("LibraryGraph.getGenreCatalogueRepository().stateLiveData()"))
        assertTrue(!viewModel.contains("getGenres("))
    }
}
