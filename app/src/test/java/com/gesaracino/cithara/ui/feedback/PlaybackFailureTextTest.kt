package com.gesaracino.cithara.ui.feedback

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.service.PlaybackFailureNotice
import com.gesaracino.cithara.util.PlaybackFailureReason
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** The popup's sentence for each reason, in English and in Italian. */
@RunWith(AndroidJUnit4::class)
class PlaybackFailureTextTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    private fun text(reason: PlaybackFailureReason, code: Int? = null) = PlaybackFailureText.text(context, reason, code)

    @Test
    fun theConnectivityReasonsSayTheUserIsOffline() {
        val offline = "You're offline. Couldn't play this song."
        assertEquals(offline, text(PlaybackFailureReason.NO_CONNECTION))
        assertEquals(offline, text(PlaybackFailureReason.SERVER_STOPPED))
    }

    @Test
    fun theOtherReasonsFollowTheTitleWithTheirSentence() {
        assertEquals("Couldn't play this song. The server refused access.", text(PlaybackFailureReason.ACCESS_REFUSED))
        assertEquals("Couldn't play this song. The song isn't on the server any more.", text(PlaybackFailureReason.NOT_ON_SERVER))
        assertEquals("Couldn't play this song. This file's format isn't supported.", text(PlaybackFailureReason.UNSUPPORTED_FORMAT))
        assertEquals("Couldn't play this song. The server didn't accept the sign-in.", text(PlaybackFailureReason.SIGNIN_PROBLEM))
        assertEquals("Couldn't play this song. Something went wrong.", text(PlaybackFailureReason.OTHER))
    }

    @Test
    fun aServerErrorShowsItsNumber() {
        assertEquals("Couldn't play this song. The server returned error 60.", text(PlaybackFailureReason.SERVER_ERROR, 60))
        assertEquals("Couldn't play this song. Something went wrong.", text(PlaybackFailureReason.SERVER_ERROR, null))
    }

    @Test
    fun aConnectivityReasonIgnoresTheCode() {
        assertEquals("You're offline. Couldn't play this song.", text(PlaybackFailureReason.NO_CONNECTION, 60))
    }

    @Test
    fun aNoticeReadsAsItsReasonAndCode() {
        val notice = PlaybackFailureNotice(7L, "song-1", PlaybackFailureReason.SERVER_ERROR, 30)
        assertEquals("Couldn't play this song. The server returned error 30.", PlaybackFailureText.text(context, notice))
    }

    @Test
    @Config(qualifiers = "it")
    fun theOfflineSentenceIsTranslated() {
        assertEquals("Sei offline. Impossibile riprodurre il brano.", text(PlaybackFailureReason.NO_CONNECTION))
    }

    @Test
    @Config(qualifiers = "ja")
    fun theJapaneseSentenceHasNoSpaceBeforeTheReason() {
        assertEquals("この曲を再生できませんでした。問題が発生しました。", text(PlaybackFailureReason.OTHER))
    }
}
