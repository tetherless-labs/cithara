package com.gesaracino.cithara.ui.feedback

import com.gesaracino.cithara.testutil.awaitOnTheMainThread
import android.app.Activity
import android.content.Context
import android.os.Bundle
import android.os.Looper
import android.os.SystemClock
import android.view.ContextThemeWrapper
import android.widget.FrameLayout
import androidx.coordinatorlayout.widget.CoordinatorLayout
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.R
import com.gesaracino.cithara.service.QueueSnapshot
import com.gesaracino.cithara.viewmodel.PlaylistChooserViewModel
import com.google.android.material.snackbar.BaseTransientBottomBar
import com.google.android.material.snackbar.Snackbar
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowToast
import java.time.Duration

/**
 * What the user reads after "Add to queue", "Play next", "Add to playlist" and "Download", and where
 * it goes when the main activity cannot show a snackbar. Runs on the JVM with Robolectric.
 */
@RunWith(AndroidJUnit4::class)
class ActionFeedbackTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    private fun activity(): Activity = Robolectric.buildActivity(Activity::class.java).setup().get()

    @Test
    fun anActivityThatIsNotTheMainOneGetsAToast() {
        ActionFeedback.show(activity(), "Added to Road trip", R.string.action_feedback_view) { }

        assertEquals("Added to Road trip", ShadowToast.getTextOfLatestToast())
        assertEquals(1, ShadowToast.shownToastCount())
    }

    // ---- a sheet over the whole screen (Up next) shows the messages itself

    private class Shown(val text: CharSequence, val actionLabel: Int, val action: Runnable?)

    private fun overlayActivity(): OverlayActivity = Robolectric.buildActivity(OverlayActivity::class.java).setup().get()

    @Test
    fun whileASheetCoversTheScreenTheMessageAndItsActionGoIntoIt() {
        val activity = overlayActivity()
        val shown = mutableListOf<Shown>()
        activity.overlay = ActionFeedback.OverlayHost { text, label, action -> shown += Shown(text, label, action) }
        var opened = false

        ActionFeedback.show(activity, "Added to Road trip", R.string.action_feedback_view) { opened = true }

        assertEquals(1, shown.size)
        assertEquals("Added to Road trip", shown[0].text.toString())
        assertEquals(R.string.action_feedback_view, shown[0].actionLabel)
        shown[0].action!!.run()
        assertTrue(opened)
        assertNull(ShadowToast.getLatestToast())
    }

    @Test
    fun aMessageWithoutAnActionReachesTheSheetWithoutALabel() {
        val activity = overlayActivity()
        val shown = mutableListOf<Shown>()
        activity.overlay = ActionFeedback.OverlayHost { text, label, action -> shown += Shown(text, label, action) }

        ActionFeedback.show(activity, R.string.player_queue_empty)

        assertEquals(context.getString(R.string.player_queue_empty), shown.single().text.toString())
        assertEquals(0, shown.single().actionLabel)
        assertNull(shown.single().action)
    }

    @Test
    fun onceTheSheetIsGoneTheMessageGoesBackToTheActivity() {
        val activity = overlayActivity()
        activity.overlay = null

        ActionFeedback.show(activity, "Added to Road trip")

        // Not the main activity here, so its usual way out: a toast.
        assertEquals("Added to Road trip", ShadowToast.getTextOfLatestToast())
    }

    @Test
    fun noActivityShowsNothing() {
        ActionFeedback.show(null, "Anything")

        assertNull(ShadowToast.getLatestToast())
    }

    @Test
    fun aCallbackThreadIsMovedToTheMainThread() {
        val activity = activity()
        val thread = Thread { ActionFeedback.show(activity, "From the network") }
        thread.start()
        thread.join()
        assertNull(ShadowToast.getLatestToast())

        shadowOf(Looper.getMainLooper()).idle()

        assertEquals("From the network", ShadowToast.getTextOfLatestToast())
    }

    @Test
    fun onlyTheMainActivityWithItsViewsCanShowASnackbar() {
        assertFalse(ActionFeedback.canShowSnackbar(activity()))
    }

    private fun host(): FrameLayout =
        FrameLayout(ContextThemeWrapper(context, R.style.AppTheme))

    @Test
    fun anUndoSnackbarStaysFiveSeconds() {
        assertEquals(5000, ActionFeedback.UNDO_DURATION_MS)
        assertEquals(5000, ActionFeedback.durationFor(R.string.song_bottom_sheet_undo))

        val queueReplaced = ActionFeedback.make(host(), "Queue replaced", R.string.song_bottom_sheet_undo)
        assertEquals(5000, queueReplaced.duration)

        var undone = false
        val removedTrack = ActionFeedback.undo(host(), R.string.playlist_editor_removed_track) { undone = true }
        assertEquals(5000, removedTrack.duration)
        val action = removedTrack.view.findViewById<android.widget.Button>(com.google.android.material.R.id.snackbar_action)
        assertEquals(context.getString(R.string.song_bottom_sheet_undo), action.text.toString())
        action.performClick()
        assertTrue(undone)
    }

    @Test
    fun openOfflineStaysAsLongAsUndoSoItCanBeReached() {
        assertEquals(ActionFeedback.UNDO_DURATION_MS, ActionFeedback.durationFor(R.string.open_offline_action))
        assertEquals(ActionFeedback.UNDO_DURATION_MS, ActionFeedback.durationFor(ActionFeedback.OPEN_OFFLINE_LABEL))
    }

    @Test
    fun theRetryOfAFailedSongStaysAsLongAsUndo() {
        assertEquals(ActionFeedback.UNDO_DURATION_MS, ActionFeedback.durationFor(R.string.player_error_retry))
        assertEquals(ActionFeedback.UNDO_DURATION_MS, ActionFeedback.make(host(), "Couldn't play this song.", R.string.player_error_retry).duration)
        // The other Retry (a failed load of a screen) keeps the long duration.
        assertEquals(Snackbar.LENGTH_LONG, ActionFeedback.durationFor(R.string.action_feedback_retry))
    }

    @Test
    fun aMessageWithAHandleCanBeDismissedWithoutHarmWhereNothingCanBeTakenAway() {
        // A toast and the Up next sheet's bar go by themselves: the handle does nothing.
        ActionFeedback.showWithHandle(activity(), "Couldn't play this song.", R.string.player_error_retry) { }.dismiss()
        assertEquals("Couldn't play this song.", ShadowToast.getTextOfLatestToast())

        val overlay = overlayActivity()
        val shown = mutableListOf<Shown>()
        overlay.overlay = ActionFeedback.OverlayHost { text, label, action -> shown += Shown(text, label, action) }
        ActionFeedback.showWithHandle(overlay, "Couldn't play this song.", R.string.player_error_retry) { }.dismiss()
        assertEquals(R.string.player_error_retry, shown.single().actionLabel)

        ActionFeedback.showWithHandle(null, "x", 0, null).dismiss()
    }

    @Test
    fun otherSnackbarsKeepTheirDuration() {
        assertEquals(Snackbar.LENGTH_LONG, ActionFeedback.durationFor(0))
        assertEquals(Snackbar.LENGTH_LONG, ActionFeedback.durationFor(R.string.action_feedback_retry))
        assertEquals(Snackbar.LENGTH_LONG, ActionFeedback.durationFor(R.string.action_feedback_view))

        assertEquals(Snackbar.LENGTH_LONG, ActionFeedback.make(host(), "Added to the queue", 0).duration)
        assertEquals(Snackbar.LENGTH_LONG, ActionFeedback.make(host(), "Could not load", R.string.action_feedback_retry).duration)
    }

    @Test
    fun noSongsMeansNoMessage() {
        ActionFeedback.queued(activity(), 0, false)
        ActionFeedback.downloading(activity(), 0)

        assertNull(ShadowToast.getLatestToast())
    }

    @Test
    fun queueMessagesFollowTheCountInEnglish() {
        val res = context.resources
        assertEquals("Added 1 song to the queue", ActionFeedback.queuedText(res, 1, false))
        assertEquals("Added 3 songs to the queue", ActionFeedback.queuedText(res, 3, false))
        assertEquals("1 song will play next", ActionFeedback.queuedText(res, 1, true))
        assertEquals("3 songs will play next", ActionFeedback.queuedText(res, 3, true))
        assertEquals("Downloading 1 song", res.getQuantityString(R.plurals.songs_download_started, 1, 1))
        assertEquals("Downloading 4 songs", res.getQuantityString(R.plurals.songs_download_started, 4, 4))
    }

    // ---- a download says when it waits (OUX-2.10)

    private fun downloadText(
        count: Int,
        offline: Boolean,
        wifiOnly: Boolean,
        metered: Boolean,
        deviceConnected: Boolean = !offline,
        signInNeeded: Boolean = false,
    ): String {
        val realOffline = ActionFeedback.downloadOfflineSource
        val realWifiOnly = ActionFeedback.downloadWifiOnlySource
        val realMetered = ActionFeedback.downloadMeteredSource
        val realSignIn = ActionFeedback.downloadSignInSource
        val realConnected = ActionFeedback.downloadDeviceConnectedSource
        try {
            ActionFeedback.downloadOfflineSource = java.util.function.BooleanSupplier { offline }
            ActionFeedback.downloadWifiOnlySource = java.util.function.BooleanSupplier { wifiOnly }
            ActionFeedback.downloadMeteredSource = java.util.function.BooleanSupplier { metered }
            ActionFeedback.downloadSignInSource = java.util.function.BooleanSupplier { signInNeeded }
            ActionFeedback.downloadDeviceConnectedSource = java.util.function.BooleanSupplier { deviceConnected }
            return ActionFeedback.downloadingText(context.resources, count)
        } finally {
            ActionFeedback.downloadOfflineSource = realOffline
            ActionFeedback.downloadWifiOnlySource = realWifiOnly
            ActionFeedback.downloadMeteredSource = realMetered
            ActionFeedback.downloadSignInSource = realSignIn
            ActionFeedback.downloadDeviceConnectedSource = realConnected
        }
    }

    // ---- NEW-06: the text is true of the connection status

    @Test
    fun withNoNetworkTheDownloadWaitsForBeingBackOnline() {
        assertEquals("6 songs queued. They'll download when you're back online.",
            downloadText(6, offline = true, wifiOnly = false, metered = false, deviceConnected = false))
    }

    @Test
    fun withANetworkAndTheServerAwayTheDownloadWaitsForTheServerNotForBeingBackOnline() {
        val text = downloadText(6, offline = true, wifiOnly = false, metered = false, deviceConnected = true)

        assertEquals("6 songs queued. They'll download when the server is reachable.", text)
        assertTrue("the phone is online: no promise of being back online", !text.contains("back online"))
        assertEquals("1 song queued. It will download when the server is reachable.",
            downloadText(1, offline = true, wifiOnly = true, metered = true, deviceConnected = true))
    }

    @Test
    fun whenTheServerAsksForASignInTheDownloadWaitsForIt() {
        assertEquals("3 songs queued. They'll download once you've signed in again.",
            downloadText(3, offline = false, wifiOnly = false, metered = false, signInNeeded = true))
        assertEquals("1 song queued. It will download once you've signed in again.",
            downloadText(1, offline = false, wifiOnly = false, metered = false, signInNeeded = true))
    }

    @Test
    @Config(qualifiers = "it")
    fun theServerAndSignInDownloadTextsAreInItalian() {
        assertEquals("6 brani in coda. Verranno scaricati quando il server sarà raggiungibile.",
            downloadText(6, offline = true, wifiOnly = false, metered = false, deviceConnected = true))
        assertEquals("1 brano in coda. Verrà scaricato dopo un nuovo accesso.",
            downloadText(1, offline = false, wifiOnly = false, metered = false, signInNeeded = true))
    }

    @Test
    fun offlineADownloadToAppStorageSaysItIsQueuedUntilBackOnline() {
        com.gesaracino.cithara.util.Preferences.setDownloadDirectoryUri(null)

        assertEquals("6 songs queued. They'll download when you're back online.", downloadText(6, offline = true, wifiOnly = false, metered = false))
        assertEquals("1 song queued. It will download when you're back online.", downloadText(1, offline = true, wifiOnly = false, metered = false))
    }

    @Test
    fun offlineADownloadToAChosenFolderSaysTheSame() {
        com.gesaracino.cithara.util.Preferences.setDownloadDirectoryUri("content://example/tree/music")
        try {
            assertEquals("6 songs queued. They'll download when you're back online.", downloadText(6, offline = true, wifiOnly = true, metered = true))
        } finally {
            com.gesaracino.cithara.util.Preferences.setDownloadDirectoryUri(null)
        }
    }

    @Test
    fun withWifiOnlyOnAMeteredNetworkTheDownloadWaitsForWifi() {
        assertEquals("3 songs queued. They'll download when you're on Wi-Fi.", downloadText(3, offline = false, wifiOnly = true, metered = true))
        assertEquals("1 song queued. It will download when you're on Wi-Fi.", downloadText(1, offline = false, wifiOnly = true, metered = true))
    }

    @Test
    fun onlineADownloadSaysItIsDownloading() {
        assertEquals("Downloading 4 songs", downloadText(4, offline = false, wifiOnly = false, metered = true))
        assertEquals("Downloading 4 songs", downloadText(4, offline = false, wifiOnly = true, metered = false))
    }

    @Test
    @Config(qualifiers = "it")
    fun theQueuedDownloadTextsAreInItalian() {
        assertEquals("6 brani in coda. Verranno scaricati quando tornerai online.", downloadText(6, offline = true, wifiOnly = false, metered = false))
        assertEquals("1 brano in coda. Verrà scaricato quando sarai in Wi-Fi.", downloadText(1, offline = false, wifiOnly = true, metered = true))
    }

    @Test
    @Config(qualifiers = "it")
    fun queueMessagesFollowTheCountInItalian() {
        val res = context.resources
        assertEquals("Aggiunto 1 brano alla coda", ActionFeedback.queuedText(res, 1, false))
        assertEquals("Aggiunti 3 brani alla coda", ActionFeedback.queuedText(res, 3, false))
        assertEquals("1 brano sarà riprodotto subito dopo", ActionFeedback.queuedText(res, 1, true))
        assertEquals("3 brani saranno riprodotti subito dopo", ActionFeedback.queuedText(res, 3, true))
        assertEquals("Download di 1 brano", res.getQuantityString(R.plurals.songs_download_started, 1, 1))
        assertEquals("Download di 4 brani", res.getQuantityString(R.plurals.songs_download_started, 4, 4))
        assertEquals("Playlist “Estate” creata", context.getString(R.string.action_feedback_playlist_created, "Estate"))
        assertEquals("Aggiunto a Estate", context.getString(R.string.action_feedback_added_to_playlist, "Estate"))
        assertEquals("Apri", context.getString(R.string.action_feedback_view))
    }

    @Test
    fun addToPlaylistNamesThePlaylist() {
        PlaylistChooserViewModel.feedback(activity(), "42", "Road trip").onSuccess()

        assertEquals("Added to Road trip", ShadowToast.getTextOfLatestToast())
    }

    @Test
    fun addToPlaylistReportsFailuresAndDuplicates() {
        val realSource = OfflineNotice.offlineSource
        try {
            // The server answered (or the app is online): the generic failure text.
            OfflineNotice.offlineSource = { false }
            val callback = PlaylistChooserViewModel.feedback(activity(), "42", "Road trip")

            callback.onFailure()
            assertEquals(context.getString(R.string.playlist_chooser_dialog_toast_add_failure), ShadowToast.getTextOfLatestToast())

            callback.onAllSkipped()
            assertEquals(context.getString(R.string.playlist_chooser_dialog_toast_all_skipped), ShadowToast.getTextOfLatestToast())
        } finally {
            OfflineNotice.offlineSource = realSource
        }
    }

    @Test
    fun anAddQueuedWhileOnlineSaysAddedWithView() {
        val realSource = OfflineNotice.offlineSource
        val realSignIn = OfflineNotice.signInNeededSource
        try {
            OfflineNotice.offlineSource = { false }
            OfflineNotice.signInNeededSource = { false }
            val activity = overlayActivity()
            val shown = mutableListOf<Shown>()
            activity.overlay = ActionFeedback.OverlayHost { text, label, action -> shown += Shown(text, label, action) }

            PlaylistChooserViewModel.feedback(activity, "42", "Road trip").onQueued()
            // Online the phone is asked first whether the add will wait for a choice.
            awaitOnTheMainThread { shown.isNotEmpty() }

            assertEquals(1, shown.size)
            assertEquals("Added to Road trip", shown[0].text.toString())
            assertEquals(R.string.action_feedback_view, shown[0].actionLabel)
        } finally {
            OfflineNotice.offlineSource = realSource
            OfflineNotice.signInNeededSource = realSignIn
        }
    }

    @Test
    fun anAddQueuedOfflineOrForSignInSaysItIsKept() {
        val realSource = OfflineNotice.offlineSource
        val realSignIn = OfflineNotice.signInNeededSource
        try {
            OfflineNotice.offlineSource = { true }
            PlaylistChooserViewModel.feedback(activity(), "42", "Road trip").onQueued()
            assertEquals(context.getString(R.string.playlist_tracks_pending), ShadowToast.getTextOfLatestToast())

            OfflineNotice.offlineSource = { false }
            OfflineNotice.signInNeededSource = { true }
            PlaylistChooserViewModel.feedback(activity(), "42", "Road trip").onQueued()
            assertEquals(context.getString(R.string.sign_in_needed_saved), ShadowToast.getTextOfLatestToast())
        } finally {
            OfflineNotice.offlineSource = realSource
            OfflineNotice.signInNeededSource = realSignIn
        }
    }

    // ─── How long an Undo snackbar stays, with the looper running ───────────────────────────────

    /** A snackbar's life on a real, attached view: when it was fully shown and when it was gone. */
    private class Life(val snackbar: Snackbar, val host: CoordinatorLayout) {
        var shown = -1L
        var gone = -1L
        var shownCount = 0
        var dismissedCount = 0
        val start = SystemClock.uptimeMillis()

        init {
            snackbar.addCallback(object : BaseTransientBottomBar.BaseCallback<Snackbar>() {
                override fun onShown(s: Snackbar?) {
                    shown = SystemClock.uptimeMillis() - start
                    shownCount++
                }

                override fun onDismissed(s: Snackbar?, event: Int) {
                    gone = SystemClock.uptimeMillis() - start
                    dismissedCount++
                }
            })
        }

        /** Advances the main looper until the snackbar is gone, or [limitMs] passed. */
        fun runUntilGone(limitMs: Long = 20_000) {
            var t = 0L
            while (t < limitMs && gone < 0) {
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(50))
                t += 50
            }
        }

        fun snackbarsOnScreen(): Int = (0 until host.childCount).count { host.getChildAt(it) is Snackbar.SnackbarLayout }
    }

    private fun attachedHost(): CoordinatorLayout {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        activity.setTheme(R.style.AppTheme)
        val host = CoordinatorLayout(activity)
        activity.setContentView(host)
        shadowOf(Looper.getMainLooper()).idle()
        return host
    }

    private fun lifeOf(undo: Boolean): Life {
        val host = attachedHost()
        val snackbar = if (undo) {
            ActionFeedback.make(host, "Queue replaced", R.string.song_bottom_sheet_undo)
                .setAction(R.string.song_bottom_sheet_undo) { }
        } else {
            ActionFeedback.make(host, "Added to the queue", 0)
        }
        val life = Life(snackbar, host)
        snackbar.show()
        created += snackbar
        return life
    }

    // Material keeps the current snackbar in a singleton that outlives a test's activity: a snackbar
    // left over would make the next test's one wait behind it.
    private val created = mutableListOf<Snackbar>()

    @After
    fun dismissWhatTheTestLeft() {
        created.forEach { it.dismiss() }
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))
        created.clear()
    }

    @Test
    fun anUndoSnackbarShowsOnceAndGoesFiveSecondsAfterItIsShown() {
        val life = lifeOf(undo = true)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1_000))
        assertEquals(1, life.snackbarsOnScreen())
        assertEquals(1, life.shownCount)

        life.runUntilGone()

        assertEquals(1, life.dismissedCount)
        val visibleMs = life.gone - life.shown
        assertTrue("visible for $visibleMs ms", visibleMs in 5_000..5_800)
        assertEquals(0, life.snackbarsOnScreen())
    }

    @Test
    fun anUndoSnackbarIsStillThereJustBeforeFiveSeconds() {
        val life = lifeOf(undo = true)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(4_500))
        assertTrue(life.snackbar.isShownOrQueued)
        assertEquals(-1L, life.gone)
    }

    // ---- a sheet or menu that stays open shows its message inside itself

    @Test
    fun anOpenSheetShowsTheMessageInsideItselfAsTheAppsBar() {
        val sheet = attachedHost()

        ActionFeedback.showInSheet(sheet, R.string.artist_bottom_sheet_loading_tracks)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(500))

        val bar = (0 until sheet.childCount).map { sheet.getChildAt(it) }.single { it is Snackbar.SnackbarLayout }
        val text = bar.findViewById<android.widget.TextView>(com.google.android.material.R.id.snackbar_text)
        assertEquals(context.getString(R.string.artist_bottom_sheet_loading_tracks), text.text.toString())
        assertNull(ShadowToast.getLatestToast())
        // Gone on the app's long duration, like every other message.
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(3_500))
        assertEquals(0, (0 until sheet.childCount).count { sheet.getChildAt(it) is Snackbar.SnackbarLayout })
    }

    @Test
    fun aSheetThatIsAlreadyGoneSendsTheMessageToItsActivity() {
        val detached = android.view.View(activity())

        ActionFeedback.showInSheet(detached, "Copied link to clipboard")

        // Not the main activity here, so its usual way out: a toast.
        assertEquals("Copied link to clipboard", ShadowToast.getTextOfLatestToast())
    }

    // ---- an action that needs the server and did not get its answer (OUX-1.07)

    private fun withOffline(offline: Boolean, block: () -> Unit) {
        val realSource = OfflineNotice.offlineSource
        try {
            OfflineNotice.offlineSource = { offline }
            block()
        } finally {
            OfflineNotice.offlineSource = realSource
        }
    }

    private fun barText(sheet: CoordinatorLayout): String {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(500))
        val bar = (0 until sheet.childCount).map { sheet.getChildAt(it) }.single { it is Snackbar.SnackbarLayout }
        return bar.findViewById<android.widget.TextView>(com.google.android.material.R.id.snackbar_text).text.toString()
    }

    @Test
    fun theOfflineSentenceReadsAsTheHomeMixOne() {
        assertEquals(context.getString(R.string.home_mix_offline), context.getString(R.string.action_needs_server_offline))
    }

    @Test
    fun aFailedServerActionOnTheActivitySaysOfflineWhenOfflineAndTheFailureTextOtherwise() {
        withOffline(true) {
            ActionFeedback.serverActionFailed(activity(), R.string.action_load_songs_failed)
            assertEquals(context.getString(R.string.action_needs_server_offline), ShadowToast.getTextOfLatestToast())
        }
        withOffline(false) {
            ActionFeedback.serverActionFailed(activity(), R.string.action_load_songs_failed)
            assertEquals(context.getString(R.string.action_load_songs_failed), ShadowToast.getTextOfLatestToast())
        }
        assertEquals(2, ShadowToast.shownToastCount())
    }

    @Test
    fun aFailedServerActionInASheetShowsInsideItSayingOfflineWhenOffline() {
        withOffline(true) {
            val sheet = attachedHost()
            ActionFeedback.serverActionFailed(sheet, R.string.action_load_songs_failed)

            assertEquals(context.getString(R.string.action_needs_server_offline), barText(sheet))
            assertNull(ShadowToast.getLatestToast())
        }
    }

    @Test
    fun aFailedServerActionInASheetShowsTheFailureTextWhenOnline() {
        withOffline(false) {
            val sheet = attachedHost()
            ActionFeedback.serverActionFailed(sheet, R.string.action_load_songs_failed)

            assertEquals(context.getString(R.string.action_load_songs_failed), barText(sheet))
        }
    }

    @Test
    fun blockedOfflineSaysSoAndReturnsTrueOnlyWhenOffline() {
        withOffline(true) {
            val sheet = attachedHost()
            assertTrue(ActionFeedback.blockedOffline(sheet))
            assertEquals(context.getString(R.string.action_needs_server_offline), barText(sheet))

            assertTrue(ActionFeedback.blockedOffline(activity()))
            assertEquals(context.getString(R.string.action_needs_server_offline), ShadowToast.getTextOfLatestToast())
        }
        withOffline(false) {
            val before = ShadowToast.shownToastCount()
            assertFalse(ActionFeedback.blockedOffline(activity()))
            assertFalse(ActionFeedback.blockedOffline(android.view.View(activity())))
            assertEquals(before, ShadowToast.shownToastCount())
        }
    }

    @Test
    fun aFailedServerActionInASheetThatIsGoneGoesToTheActivity() {
        withOffline(true) {
            ActionFeedback.serverActionFailed(android.view.View(activity()), R.string.action_load_songs_failed)

            assertEquals(context.getString(R.string.action_needs_server_offline), ShadowToast.getTextOfLatestToast())
        }
    }

    @Test
    fun theServerActionMessagesExistInItalianToo() {
        // @Config is per test: the Italian text is its own string, not the English one.
        assertEquals("Impossibile caricare i brani. Riprova.", italian(R.string.action_load_songs_failed))
        assertEquals(italian(R.string.home_mix_offline), italian(R.string.action_needs_server_offline))
    }

    private fun italian(id: Int): String {
        val config = android.content.res.Configuration(context.resources.configuration).apply { setLocale(java.util.Locale.ITALIAN) }
        return context.createConfigurationContext(config).getString(id)
    }

    @Test
    fun theComposeBarLastsAsLongAsTheOthers() {
        assertEquals(2_750L, barDurationMillis(isUndo = false))
        assertEquals(ActionFeedback.UNDO_DURATION_MS.toLong(), barDurationMillis(isUndo = true))
    }

    // ---- "Queue replaced": Undo for songs, the plain message for a station or an episode

    private fun media(id: String, type: String? = null): MediaItem {
        val builder = MediaItem.Builder().setMediaId(id)
        if (type != null) {
            builder.setMediaMetadata(MediaMetadata.Builder().setExtras(Bundle().apply { putString("type", type) }).build())
        }
        return builder.build()
    }

    private fun playerHolding(vararg items: MediaItem): Player {
        val player = Mockito.mock(Player::class.java)
        Mockito.`when`(player.mediaItemCount).thenReturn(items.size)
        items.forEachIndexed { i, item -> Mockito.`when`(player.getMediaItemAt(i)).thenReturn(item) }
        Mockito.`when`(player.currentMediaItemIndex).thenReturn(0)
        return player
    }

    private class QueueMessages {
        val shown = mutableListOf<Shown>()
        val undone = mutableListOf<QueueSnapshot>()
    }

    private fun showQueueReplaced(replacement: QueueSnapshot.Replacement): QueueMessages {
        val activity = overlayActivity()
        val messages = QueueMessages()
        activity.overlay = ActionFeedback.OverlayHost { text, label, action -> messages.shown += Shown(text, label, action) }
        ActionFeedback.queueReplaced(activity, replacement) { messages.undone += it }
        return messages
    }

    @Test
    fun replacingSongsShowsQueueReplacedWithUndoThatPutsTheSongsBack() {
        val replacement = QueueSnapshot.decideReplacement(playerHolding(media("a"), media("b")), listOf(media("x")))

        val messages = showQueueReplaced(replacement)

        val bar = messages.shown.single()
        assertEquals(context.getString(R.string.action_feedback_queue_replaced), bar.text.toString())
        assertEquals(ActionFeedback.UNDO_LABEL, bar.actionLabel)
        assertTrue(messages.undone.isEmpty())
        bar.action!!.run()
        assertEquals(listOf(replacement.undo), messages.undone)
    }

    @Test
    fun replacingAStationOrAnEpisodeShowsQueueReplacedAloneWithoutUndo() {
        val replacement = QueueSnapshot.decideReplacement(playerHolding(media("r", "radio")), listOf(media("x")))

        val messages = showQueueReplaced(replacement)

        val bar = messages.shown.single()
        assertEquals(context.getString(R.string.action_feedback_queue_replaced), bar.text.toString())
        assertEquals(0, bar.actionLabel)
        assertNull(bar.action)
        assertTrue(messages.undone.isEmpty())
        assertEquals(Snackbar.LENGTH_LONG, ActionFeedback.durationFor(bar.actionLabel))
    }

    @Test
    fun aReplacementThatIsNotAnnouncedShowsNothing() {
        assertTrue(showQueueReplaced(QueueSnapshot.Replacement.NONE).shown.isEmpty())
        val sameStation = QueueSnapshot.decideReplacement(playerHolding(media("r", "radio")), listOf(media("r", "radio")))
        assertTrue(showQueueReplaced(sameStation).shown.isEmpty())
    }

    @Test
    fun aSnackbarWithoutUndoKeepsTheStandardLongDuration() {
        val life = lifeOf(undo = false)

        life.runUntilGone()

        val visibleMs = life.gone - life.shown
        assertTrue("visible for $visibleMs ms", visibleMs in 2_700..3_500)
    }
}

/** An activity with a sheet over the whole screen, as the main activity is while Up next is open. */
class OverlayActivity : Activity(), ActionFeedback.OverlayOwner {
    var overlay: ActionFeedback.OverlayHost? = null

    override fun getFeedbackOverlay(): ActionFeedback.OverlayHost? = overlay
}
