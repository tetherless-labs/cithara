package com.gesaracino.cithara.ui.offline

import com.gesaracino.cithara.R
import com.gesaracino.cithara.core.network.ConnectionStatus
import com.gesaracino.cithara.core.network.FailureCause
import org.junit.Assert.assertEquals
import org.junit.Test

/** The sentence of a search with nothing saved that matches, by cause (P3-A-05). */
class SearchOfflineTextTest {
    @Test
    fun noNetworkSaysTheDeviceIsOffline() {
        val text = SearchOfflineText.noMatch(ConnectionStatus.NoNetwork, "Home")
        assertEquals(SearchOfflineText.Text(R.string.search_offline_no_match, false), text)
    }

    @Test
    fun aServerThatDoesNotAnswerIsNamed() {
        val text = SearchOfflineText.noMatch(ConnectionStatus.Unreachable(FailureCause.CONNECT_REFUSED), "Home")
        assertEquals(SearchOfflineText.Text(R.string.search_server_silent_no_match, true), text)
    }

    @Test
    fun withoutAServerNameTheTextSaysTheServer() {
        val text = SearchOfflineText.noMatch(ConnectionStatus.Unreachable(FailureCause.CONNECT_REFUSED), null)
        assertEquals(SearchOfflineText.Text(R.string.search_server_silent_no_match_no_name, false), text)
    }

    @Test
    fun anOnlineStatusKeepsTheGeneralText() {
        val text = SearchOfflineText.noMatch(ConnectionStatus.Online, "Home")
        assertEquals(SearchOfflineText.Text(R.string.search_suggestion_error, false), text)
    }
}
