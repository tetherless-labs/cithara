package com.gesaracino.cithara.util

import com.gesaracino.cithara.R
import com.gesaracino.cithara.repository.AssetLookup.Status
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The decisions of the asset link navigator, pure JVM. */
class AssetLinkOutcomeTest {
    @Test
    fun onlyFoundNavigates() {
        assertTrue(AssetLinkOutcome.navigates(Status.FOUND))
        assertFalse(AssetLinkOutcome.navigates(Status.NOT_FOUND))
        assertFalse(AssetLinkOutcome.navigates(Status.UNREACHABLE))
    }

    @Test
    fun foundHasNothingToSay() {
        for (type in listOf("song", "album", "artist", "playlist")) {
            assertEquals(0, AssetLinkOutcome.message(type, Status.FOUND))
        }
    }

    @Test
    fun goneSaysWhichKindIsNoLongerOnTheServer() {
        assertEquals(R.string.asset_link_error_song, AssetLinkOutcome.message(AssetLinkUtil.TYPE_SONG, Status.NOT_FOUND))
        assertEquals(R.string.asset_link_error_album, AssetLinkOutcome.message(AssetLinkUtil.TYPE_ALBUM, Status.NOT_FOUND))
        assertEquals(R.string.asset_link_error_artist, AssetLinkOutcome.message(AssetLinkUtil.TYPE_ARTIST, Status.NOT_FOUND))
        assertEquals(R.string.asset_link_error_playlist, AssetLinkOutcome.message(AssetLinkUtil.TYPE_PLAYLIST, Status.NOT_FOUND))
    }

    @Test
    fun notBeingAbleToCheckSaysCheckTheConnectionForEveryKind() {
        for (type in listOf("song", "album", "artist", "playlist")) {
            assertEquals(R.string.asset_link_error_unreachable, AssetLinkOutcome.message(type, Status.UNREACHABLE))
        }
    }

    @Test
    fun aLateAnswerToAnOlderLinkIsDropped() {
        assertTrue(AssetLinkOutcome.shouldDeliver(3, 3, 7, 7))
        assertFalse(AssetLinkOutcome.shouldDeliver(2, 3, 7, 7))
    }

    @Test
    fun anAnswerAfterTheUserWentToAnotherScreenIsDropped() {
        assertFalse(AssetLinkOutcome.shouldDeliver(3, 3, 7, 8))
        assertFalse("signed out meanwhile", AssetLinkOutcome.shouldDeliver(3, 3, 7, 0))
    }

    @Test
    fun anAnswerThatCameWhileTheAppWasStartingStillActs() {
        assertTrue(AssetLinkOutcome.shouldDeliver(1, 1, 0, 7))
    }

    @Test
    fun anArtistThatIsGoneIsSaidToBeGoneWhateverTheScreensOwnText() {
        assertEquals(
            R.string.asset_link_error_artist,
            AssetLinkOutcome.artistFailureMessage(Status.NOT_FOUND, R.string.album_error_retrieving_artist),
        )
    }

    @Test
    fun anArtistThatCannotBeOpenedUsesTheScreensOwnText() {
        assertEquals(
            R.string.song_bottom_sheet_error_retrieving_artist,
            AssetLinkOutcome.artistFailureMessage(Status.UNREACHABLE, R.string.song_bottom_sheet_error_retrieving_artist),
        )
    }

    @Test
    fun onlyTheSongThatIsPlayingIsTheCurrentOne() {
        assertTrue(AssetLinkOutcome.isCurrentSong("s1", "s1"))
        assertFalse(AssetLinkOutcome.isCurrentSong("s1", "s2"))
        assertFalse(AssetLinkOutcome.isCurrentSong("s1", null))
        assertFalse(AssetLinkOutcome.isCurrentSong("s1", ""))
        assertFalse(AssetLinkOutcome.isCurrentSong("", ""))
        assertFalse(AssetLinkOutcome.isCurrentSong(null, null))
    }
}
