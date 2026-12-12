package com.gesaracino.cithara.ui.fragment

import com.gesaracino.cithara.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The taps of Best of, Discovery and Made for you (AOS-12), as source: the fragment needs
 * `MainActivity`, so what it does is pinned here, and what is decided is tested in `HomeMixesTest`.
 * The fragment shows "starting" and then plays or says why not; it holds no rule of its own.
 */
class HomeMixTapsSourceTest {
    private val root: File = listOf(".", "app").map { File(it) }.first { File(it, "src/main/java").isDirectory }
    private val base = File(root, "src/main/java/com/gesaracino/cithara")

    private val fragment = File(base, "ui/fragment/HomeTabMusicFragment.java").readText()
    private val homeViewModel = File(base, "viewmodel/HomeViewModel.java").readText()
    private val artistAdapter = File(base, "ui/adapter/ArtistAdapter.java").readText()

    private fun body(text: String, from: String, to: String) = text.substringAfter(from).substringBefore(to)

    @Test
    fun bestOfSaysItIsStartingAndFollowsTheViewModelsDecision() {
        val click = body(fragment, "public void onArtistClick(Bundle bundle)", "public void onArtistLongClick")

        assertTrue(click.contains("followMix(homeViewModel.startBestOf(artist), R.string.artist_adapter_radio_station_starting)"))
        // "Searching…": the line the section used to say at its tap, kept for Best of.
        assertEquals("Searching…", stringOf("artist_adapter_radio_station_starting"))
    }

    @Test
    fun discoveryAndMadeForYouSayTheyAreGeneratingTheMix() {
        val click = body(fragment, "public void onMediaClick(Bundle bundle)", "public void onMediaLongClick")

        assertTrue(click.contains("followMix(homeViewModel.startMix(track), R.string.bottom_sheet_generating_instant_mix)"))
    }

    @Test
    fun theStartingLineIsShownOnlyForATapNotDecidedAtOnceAndTheResultStartsTheQueueOrSaysWhy() {
        val follow = body(fragment, "private void followMix(", "public void onMediaLongClick")

        assertTrue(follow.contains("if (start.getValue() == null) ActionFeedback.show(activity, starting);"))
        assertTrue(follow.contains("start.observe(getViewLifecycleOwner()"))
        assertTrue(follow.contains("MediaManager.startQueue(mediaBrowserListenableFuture, ((MixStart.Play) result).getSongs(), 0);"))
        assertTrue(follow.contains("ActionFeedback.show(activity, ((MixStart.Say) result).getMessage());"))
        assertFalse("no toast", follow.contains("Toast"))
    }

    @Test
    fun theFragmentHoldsNoRuleOfItsOwnForTheNewestTapOrTheRatingFilterOfTheMixes() {
        val click = body(fragment, "public void onMediaClick(Bundle bundle)", "public void onMediaLongClick") +
            body(fragment, "public void onArtistClick(Bundle bundle)", "public void onArtistLongClick")

        assertFalse(click.contains("playbackStarted"))
        assertFalse(click.contains("postDelayed"))
        assertFalse(click.contains("ratingFilter"))
        assertFalse(fragment.contains("getArtistBestOf") || fragment.contains("getMediaInstantMix") || fragment.contains("getArtistInstantMix"))
    }

    @Test
    fun theViewModelAsksTheServerWithTheReportingCallsAndReadsTheSavedTopSongs() {
        assertTrue(homeViewModel.contains("songRepository.getInstantMixReporting(track.getId(), SeedType.TRACK, 20, onOutcome)"))
        assertTrue(homeViewModel.contains("artistRepository.getTopSongs(artist.getId(), artist.getName(), HomeMixes.SAVED_COUNT, onOutcome)"))
        assertTrue(homeViewModel.contains("OfflineNotice::isOffline"))
        assertTrue(homeViewModel.contains("store.readTopSongsAsync(serverId, artistId, callback)"))
        assertFalse(homeViewModel.contains("songRepository.getInstantMix("))
    }

    @Test
    fun theArtistAdapterHasNoMixModeAnyMore() {
        assertFalse(artistAdapter.contains("MEDIA_MIX"))
        assertTrue(artistAdapter.contains("public ArtistAdapter(ClickCallback click, boolean bestOf)"))
    }

    private fun stringOf(name: String): String {
        val res = File(root, "src/main/res/values/strings.xml").readText()
        return Regex("""<string name="$name">(.*?)</string>""").find(res)!!.groupValues[1]
    }

    @Test
    fun theNewSentencesExistAndSayWhatWasAsked() {
        for (id in listOf(R.string.home_mix_offline, R.string.home_mix_failed, R.string.home_mix_no_songs, R.string.home_best_of_failed, R.string.home_best_of_no_songs)) {
            assertTrue(id != 0)
        }
        assertEquals("You\\'re offline. This needs your server: try again when you\\'re back online.", stringOf("home_mix_offline"))
        assertEquals("Couldn\\'t start the mix. Try again.", stringOf("home_mix_failed"))
        assertEquals("No songs found for this mix.", stringOf("home_mix_no_songs"))
    }
}
