package com.gesaracino.cithara.ui.feedback

import com.gesaracino.cithara.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class PodcastChangeTextTest {
    @Test fun aRefusedChangeSaysTheServerRefusedItNotThatItCouldNotBeSavedHere() {
        val refused = LegacyActionMessages.podcastChangeTextFor("refused")
        assertEquals(R.string.session_error_server_refused, refused)
        assertNotEquals("a local save failure", R.string.podcast_action_failed, refused)
    }

    @Test fun theOtherStatesKeepTheirOwnTexts() {
        assertEquals(R.string.podcast_action_sign_in, LegacyActionMessages.podcastChangeTextFor("auth"))
        assertEquals(R.string.podcast_action_uncertain, LegacyActionMessages.podcastChangeTextFor("uncertain"))
    }

    @Test fun aWaitingOrConfirmedChangeAnnouncesNothing() {
        for (state in listOf("pending", "retry", "sending", "confirmed", null)) assertEquals(state, 0, LegacyActionMessages.podcastChangeTextFor(state))
    }
}
