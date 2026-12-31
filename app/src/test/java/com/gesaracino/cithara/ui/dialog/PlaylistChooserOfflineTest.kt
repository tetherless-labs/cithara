package com.gesaracino.cithara.ui.dialog

import android.app.Activity
import android.app.Application
import android.app.Dialog
import android.os.Looper
import androidx.lifecycle.LifecycleOwner
import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.R
import com.gesaracino.cithara.library.playlist.PlaylistMetadataBridge
import com.gesaracino.cithara.subsonic.models.Child
import com.gesaracino.cithara.ui.feedback.OfflineNotice
import com.gesaracino.cithara.viewmodel.PlaylistChooserViewModel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.mockito.Mockito.mockStatic
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.eq
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowToast
import java.util.function.BiConsumer

/**
 * OUX-2.09 (Q1): offline, tapping a saved playlist in the chooser adds the songs through the playlist
 * outbox (an `append` row) and says they are kept on this phone; nothing refuses. The dialog itself
 * needs the library graph to list playlists, so this drives what its tap does: the chooser view model
 * with the outbox bridge captured. The click handler in the dialog has no offline branch left
 * (OfflineNoticeAuditTest).
 */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class PlaylistChooserOfflineTest {
    private val context: Application = ApplicationProvider.getApplicationContext()
    private val realOffline = OfflineNotice.offlineSource
    private val realSignIn = OfflineNotice.signInNeededSource

    @Before
    fun setUp() {
        OfflineNotice.signInNeededSource = { false }
    }

    @After
    fun restore() {
        OfflineNotice.offlineSource = realOffline
        OfflineNotice.signInNeededSource = realSignIn
    }

    /** Taps "Road trip" with one song; returns what the outbox bridge was asked and answers "saved". */
    private fun tapSavedPlaylist(songs: Int = 1, queued: Int = songs): String {
        val activity: Activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val chooser = PlaylistChooserViewModel(context)
        chooser.setSongsToAdd(ArrayList((1..songs).map { Child("s$it") }))
        var action = ""
        mockStatic(PlaylistMetadataBridge::class.java).use { bridge ->
            // The phone holds a copy of the playlist: the add is queued without reading the server first.
            bridge.`when`<Unit> { PlaylistMetadataBridge.hasBase(any(), any()) }
                .thenAnswer { (it.arguments[1] as java.util.function.Consumer<Boolean>).accept(true) }
            // Online the phone is asked whether the add will wait for a choice: here it will not.
            bridge.`when`<Unit> { PlaylistMetadataBridge.willProbablyWait(any(), any(), any(), any(), any()) }
                .thenAnswer { (it.arguments[4] as java.util.function.Consumer<Boolean>).accept(false) }
            val saved = argumentCaptor<BiConsumer<Boolean, Int>>()
            chooser.addSongsToPlaylist(mock(LifecycleOwner::class.java), mock(Dialog::class.java), activity, "p1", "Road trip")
            val act = argumentCaptor<String>()
            bridge.verify {
                PlaylistMetadataBridge.enqueueTracks(
                    eq("p1"), act.capture(), anyOrNull(), anyOrNull(), any(), anyOrNull(), any(), any(), any(), saved.capture(),
                )
            }
            action = act.firstValue
            saved.firstValue.accept(true, queued)
        }
        shadowOf(Looper.getMainLooper()).idle()
        return action
    }

    @Test
    fun offlineAnAddIsQueuedAsAnAppendAndSaysItIsKeptOnThePhone() {
        OfflineNotice.offlineSource = { true }

        val action = tapSavedPlaylist()

        assertEquals("append", action)
        assertEquals(context.getString(R.string.playlist_tracks_pending), ShadowToast.getTextOfLatestToast())
        assertEquals(1, ShadowToast.shownToastCount())
    }

    @Test
    fun onlineTheSameTapSaysItWasAdded() {
        OfflineNotice.offlineSource = { false }

        tapSavedPlaylist()

        assertEquals("Added to Road trip", ShadowToast.getTextOfLatestToast())
        assertNotEquals(context.getString(R.string.playlist_tracks_pending), ShadowToast.getTextOfLatestToast())
    }

    @Test
    fun onlineWhenEverySongWasAlreadyInThePlaylistTheAnswerIsAllSkippedNotAdded() {
        OfflineNotice.offlineSource = { false }

        tapSavedPlaylist(songs = 2, queued = 0)

        assertEquals(context.getString(R.string.playlist_chooser_dialog_toast_all_skipped), ShadowToast.getTextOfLatestToast())
    }

    @Test
    fun onlineWhenSomeSongsWereDuplicatesTheAnswerGivesTheCounts() {
        OfflineNotice.offlineSource = { false }

        tapSavedPlaylist(songs = 3, queued = 1)

        assertEquals("Added 1 of 3 songs to Road trip; the others were already in it", ShadowToast.getTextOfLatestToast())
    }

    @Test
    fun offlineWhenSomeSongsWereDuplicatesTheAnswerSaysTheChangeIsKeptOnThePhone() {
        OfflineNotice.offlineSource = { true }

        tapSavedPlaylist(songs = 3, queued = 1)

        assertEquals(context.getString(R.string.playlist_tracks_pending), ShadowToast.getTextOfLatestToast())
    }

    @Test
    fun onlineAnAddQueuedWithoutReadingThePlaylistDoesNotClaimTheSongsWereAdded() {
        OfflineNotice.offlineSource = { false }
        val activity: Activity = Robolectric.buildActivity(Activity::class.java).setup().get()

        PlaylistChooserViewModel.feedback(activity, "p1", "Road trip").onQueuedUnchecked()
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals("Adding to Road trip. Songs already in it will be skipped.", ShadowToast.getTextOfLatestToast())
    }

    @Test
    fun offlineAnUncheckedAddSaysItIsKeptOnThePhone() {
        OfflineNotice.offlineSource = { true }
        val activity: Activity = Robolectric.buildActivity(Activity::class.java).setup().get()

        PlaylistChooserViewModel.feedback(activity, "p1", "Road trip").onQueuedUnchecked()
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals(context.getString(R.string.playlist_tracks_pending), ShadowToast.getTextOfLatestToast())
    }

    @Test
    fun whileASignInIsNeededTheTapSaysItIsSentAfterSigningIn() {
        OfflineNotice.offlineSource = { false }
        OfflineNotice.signInNeededSource = { true }

        tapSavedPlaylist()

        assertEquals(context.getString(R.string.sign_in_needed_saved), ShadowToast.getTextOfLatestToast())
    }
}
