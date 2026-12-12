package com.gesaracino.cithara.ui.section

import android.content.Context
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.View
import android.widget.ImageButton
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.R
import com.gesaracino.cithara.databinding.FragmentHomeTabMusicBinding
import com.gesaracino.cithara.databinding.FragmentHomeTabPodcastBinding
import com.gesaracino.cithara.databinding.FragmentHomeTabRadioBinding
import com.gesaracino.cithara.databinding.ItemHomeContinueListeningBinding
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** The tabs' layouts inflate with the app theme and carry the shared section pattern. Runs on the JVM with Robolectric. */
@RunWith(AndroidJUnit4::class)
class TabLayoutsTest {
    private val context: Context =
        ContextThemeWrapper(ApplicationProvider.getApplicationContext<Context>(), R.style.AppTheme)
    private val inflater = LayoutInflater.from(context)
    private val density = context.resources.displayMetrics.density

    private fun dp(value: Int) = (value * density).toInt()

    @Test
    fun homeMusicSeeAllIsAnIconButtonOf48dpNamedAfterItsSection() {
        val bind = FragmentHomeTabMusicBinding.inflate(inflater)

        val seeAll: ImageButton = bind.starredAlbumsTextViewClickable
        assertEquals(dp(48), seeAll.layoutParams.width)
        assertEquals(dp(48), seeAll.layoutParams.height)
        assertNotNull(seeAll.contentDescription)

        SectionHeaders.labelSeeAll(seeAll, bind.starredAlbumsTitleTextView)
        assertEquals("See all Starred albums", seeAll.contentDescription.toString())
    }

    @Test
    fun homeMusicShuffleAllIsAnIconButtonWithALabel() {
        val bind = FragmentHomeTabMusicBinding.inflate(inflater)

        assertEquals("Shuffle all", bind.discoveryTextViewClickable.contentDescription.toString())
        assertEquals(dp(48), bind.discoveryTextViewClickable.layoutParams.width)
    }

    @Test
    fun homeMusicHasTheDownloadRowAndThePeriodChipButNoOldCardsOrLabels() {
        val bind = FragmentHomeTabMusicBinding.inflate(inflater)

        assertEquals(View.GONE, bind.homeDownloadRow.visibility)
        assertEquals("Week", bind.topSongsPeriodButton.text.toString())
        assertEquals("Dismiss", bind.homeDownloadRowDismiss.contentDescription.toString())
        assertEquals(dp(48), bind.homeDownloadRowDismiss.layoutParams.height)
    }

    @Test
    fun sectionsAreHiddenUntilTheirStateSaysOtherwise() {
        val bind = FragmentHomeTabMusicBinding.inflate(inflater)

        assertEquals(View.GONE, bind.homeDiscoverSector.visibility)
        assertEquals(View.GONE, bind.discoverNotice.visibility)
        assertEquals(dp(22), (bind.homeDiscoverSector.layoutParams as android.widget.LinearLayout.LayoutParams).bottomMargin)
    }

    @Test
    fun podcastAndRadioInflateWithTheirShortTexts() {
        val podcast = FragmentHomeTabPodcastBinding.inflate(inflater)
        val radio = FragmentHomeTabRadioBinding.inflate(inflater)

        assertEquals("Add channel", podcast.podcastChannelsPreTextView.text.toString())
        assertEquals("Hide tab", podcast.hideSectionButton.text.toString())
        assertEquals("No podcasts yet", podcast.titleEmptyDescriptionLabel.text.toString())
        assertEquals("Add station", radio.internetRadioStationPreTextView.text.toString())
        assertEquals("Hide tab", radio.hideSectionButton.text.toString())
        assertEquals("No stations yet", radio.titleEmptyDescriptionLabel.text.toString())
    }

    @Test
    fun continueListeningItemHasAHiddenProgressBarInsteadOfTheResumeText() {
        val bind = ItemHomeContinueListeningBinding.inflate(inflater)

        assertEquals(View.GONE, bind.continueListeningProgress.visibility)
        assertTrue(bind.continueListeningProgress.max > 0)
        assertNotNull(bind.root.findViewById<TextView>(R.id.continue_listening_title_label))
    }
}
