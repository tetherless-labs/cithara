package com.gesaracino.cithara.ui.fragment

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The tap on the player's Instant mix chip (PMX-1), as source: the player fragment needs
 * `MainActivity` and a media browser, so what it does is pinned here, and what is decided is tested
 * in `PlayerInstantMixTest`. The fragment says "generating" at every tap, hands the request to the
 * view model, and inserts the songs and says "added n" or says why not; it holds no rule of its own.
 */
class PlayerInstantMixTapSourceTest {
    private val root: File = listOf(".", "app").map { File(it) }.first { File(it, "src/main/java").isDirectory }
    private val base = File(root, "src/main/java/com/gesaracino/cithara")

    private val fragment = File(base, "ui/fragment/PlayerControllerFragment.java").readText()
    private val viewModel = File(base, "viewmodel/PlayerBottomSheetViewModel.java").readText()

    private fun body(text: String, from: String, to: String) = text.substringAfter(from).substringBefore(to)

    private val tap = body(fragment, "private void startInstantMix()", "/** A radio station is not a song")

    @Test
    fun theTapSaysItIsGeneratingBeforeAnythingElse() {
        val say = tap.indexOf("ActionFeedback.show(getActivity(), R.string.bottom_sheet_generating_instant_mix);")
        val start = tap.indexOf("playerBottomSheetViewModel.startInstantMix(")

        assertTrue(say >= 0)
        assertTrue("the line comes at the tap, before the request", say < start)
    }

    @Test
    fun aTapWhileOneIsPendingStartsAndInsertsNothing() {
        assertTrue(tap.contains("if (outcome == null) return;"))
        assertTrue("the message comes before that check, so a second tap also answers", tap.indexOf("generating_instant_mix") < tap.indexOf("if (outcome == null) return;"))
    }

    @Test
    fun theResultInsertsRightAfterThePlayingSongAndSaysHowManyOrSaysWhy() {
        assertTrue(tap.contains("outcome.observe(getViewLifecycleOwner()"))
        assertTrue(tap.contains("MediaManager.enqueue(mediaBrowserListenableFuture, insert.getSongs(), true);"))
        assertTrue(tap.contains("ActionFeedback.queued(getActivity(), insert.getCount(), false);"))
        assertTrue(tap.contains("ActionFeedback.show(getActivity(), ((InstantMixResult.Say) result).getMessage());"))
        assertFalse("no toast", tap.contains("Toast"))
    }

    @Test
    fun theFragmentHoldsNoRuleOfItsOwn() {
        assertFalse(tap.contains("OfflineNotice"))
        assertFalse(tap.contains("isEmpty()"))
        assertFalse(tap.contains("getMediaInstantMix"))
    }

    @Test
    fun theViewModelSendsTheReportingCallForTwentySongsWithNoOfflineShortcut() {
        val build = body(viewModel, "new PlayerInstantMix(", "\n    }")

        assertTrue(build.contains("songRepository.getInstantMixReporting(song.getId(), Constants.SeedType.TRACK, 20, onOutcome)"))
        assertTrue(build.contains("OfflineNotice::isOffline"))
        assertFalse(viewModel.contains("songRepository.getInstantMix("))
    }

    @Test
    fun theChipStaysHiddenForRadioAndPodcastItems() {
        assertTrue(body(fragment, "private void setSongActionChipsVisible", "/** Shows the chips").contains("chipInstantMix.setVisibility(visibility);"))
        assertEquals(1, Regex("chipInstantMix.setOnClickListener").findAll(fragment).count())
    }
}
