package com.gesaracino.cithara.ui.section

import android.content.Context
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.View
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.R
import com.gesaracino.cithara.databinding.FragmentHomeTabRadioBinding
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith

/**
 * AOS-8: what the Radio tab shows in each state, on its real layout. The stations and the title row for data,
 * the tab's own empty state (illustration, "No stations yet", Hide tab) when the server answered with no station,
 * a centred message offline or after a failure, and the "Add station" button in every one of them, so a station of
 * the device can be added with no server.
 */
@RunWith(AndroidJUnit4::class)
class RadioTabViewsTest {
    private val context: Context =
        ContextThemeWrapper(ApplicationProvider.getApplicationContext<Context>(), R.style.AppTheme)
    private val bind = FragmentHomeTabRadioBinding.inflate(LayoutInflater.from(context))

    private fun show(state: SectionState) = RadioTabViews.apply(
        state, bind.internetRadioStationTitleRow, bind.internetRadioStationRecyclerView, bind.emptyRadioStationLayout,
        bind.internetRadioStationMessageLayout, bind.internetRadioStationMessageTextView, bind.internetRadioStationNoticeTextView,
    )

    private class Shown(
        val title: Int, val list: Int, val empty: Int, val message: Int, val notice: Int, val add: Int,
    )

    private fun shown() = Shown(
        title = bind.internetRadioStationTitleRow.visibility,
        list = bind.internetRadioStationRecyclerView.visibility,
        empty = bind.emptyRadioStationLayout.visibility,
        message = bind.internetRadioStationMessageLayout.visibility,
        notice = bind.internetRadioStationNoticeTextView.visibility,
        add = bind.internetRadioStationPreTextView.visibility,
    )

    @Test
    fun theTabStartsWithNothingShownButTheAddButton() {
        val s = shown()
        assertEquals(View.GONE, s.empty)
        assertEquals(View.GONE, s.message)
        assertEquals(View.GONE, s.notice)
        assertEquals(View.VISIBLE, s.add)
    }

    @Test
    fun stationsShowTheListAndTheTitleRow() {
        show(SectionState.DATA)

        val s = shown()
        assertEquals(View.VISIBLE, s.title)
        assertEquals(View.VISIBLE, s.list)
        assertEquals(View.GONE, s.empty)
        assertEquals(View.GONE, s.message)
        assertEquals(View.GONE, s.notice)
    }

    @Test
    fun stationsThatCouldNotBeRefreshedShowTheSavedStationsWithTheCalmNoticeNotAnError() {
        show(SectionState.DATA_WITH_NOTICE)

        val s = shown()
        assertEquals(View.VISIBLE, s.title)
        assertEquals(View.VISIBLE, s.list)
        assertEquals(View.VISIBLE, s.notice)
        assertEquals(
            "This server’s radio stations aren’t available right now. Showing the stations saved on this phone.",
            bind.internetRadioStationNoticeTextView.text.toString(),
        )
        assertEquals(View.GONE, s.message)
        assertEquals(View.GONE, s.empty)
    }

    @Test
    fun offlineWithNoStationSaysNotAvailableOffline() {
        show(SectionState.UNAVAILABLE_OFFLINE)

        val s = shown()
        assertEquals(View.VISIBLE, s.message)
        assertEquals("You're offline, and nothing is saved on your device yet", bind.internetRadioStationMessageTextView.text.toString())
        assertEquals(View.GONE, s.list)
        assertEquals(View.GONE, s.title)
        assertEquals(View.GONE, s.empty)
        assertEquals(View.GONE, s.notice)
    }

    @Test
    fun aFailureWithNoStationSavedSaysSoCalmlyNotCouldntUpdateNorNoStationsYet() {
        show(SectionState.NOTICE_ONLY)

        val s = shown()
        assertEquals(View.VISIBLE, s.message)
        assertEquals("This server’s radio stations aren’t available right now.", bind.internetRadioStationMessageTextView.text.toString())
        assertEquals(View.GONE, s.list)
        assertEquals(View.GONE, s.title)
        assertEquals(View.GONE, s.empty)
        assertEquals(View.GONE, s.notice)
    }

    @Test
    fun noStateOfTheTabEverSaysCouldntUpdate() {
        for (state in SectionState.values()) {
            show(state)
            assertFalse("$state", bind.internetRadioStationNoticeTextView.text.toString() == "Couldn't update" && bind.internetRadioStationNoticeTextView.visibility == View.VISIBLE)
            assertFalse("$state", bind.internetRadioStationMessageTextView.text.toString() == "Couldn't update" && bind.internetRadioStationMessageLayout.visibility == View.VISIBLE)
        }
    }

    @Test
    fun theServerAnsweringWithNoStationShowsTheTabsOwnEmptyState() {
        show(SectionState.EMPTY)

        val s = shown()
        assertEquals(View.VISIBLE, s.empty)
        assertEquals("No stations yet", bind.titleEmptyDescriptionLabel.text.toString())
        assertEquals(View.VISIBLE, bind.emptyDescriptionImageView.visibility)
        assertEquals("Hide tab", bind.hideSectionButton.text.toString())
        assertEquals(View.GONE, s.list)
        assertEquals(View.GONE, s.title)
        assertEquals(View.GONE, s.message)
        assertEquals(View.GONE, s.notice)
    }

    @Test
    fun whileLoadingTheTabSaysLoadingBeforeTheStationsArrive() {
        show(SectionState.LOADING)

        val s = shown()
        assertEquals(View.GONE, s.title)
        assertEquals(View.GONE, s.empty)
        assertEquals(View.GONE, s.list)
        assertEquals(View.VISIBLE, s.message)
        assertEquals("Loading…", bind.internetRadioStationMessageTextView.text.toString())
        assertEquals(View.GONE, s.notice)
    }

    @Test
    fun theAddButtonStaysInEveryState() {
        for (state in SectionState.values()) {
            show(state)
            assertEquals("$state", View.VISIBLE, bind.internetRadioStationPreTextView.visibility)
            assertEquals("$state", "Add station", bind.internetRadioStationPreTextView.text.toString())
            assertEquals("$state", true, bind.internetRadioStationPreTextView.isEnabled)
        }
    }

    @Test
    fun leavingTheEmptyStateForDataShowsTheListAgain() {
        show(SectionState.EMPTY)
        show(SectionState.DATA)

        val s = shown()
        assertEquals(View.VISIBLE, s.list)
        assertEquals(View.VISIBLE, s.title)
        assertEquals(View.GONE, s.empty)
    }
}
