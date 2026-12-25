package com.gesaracino.cithara.ui.feedback

import android.app.Activity
import androidx.annotation.StringRes
import androidx.annotation.VisibleForTesting
import com.gesaracino.cithara.R
import com.gesaracino.cithara.library.LibraryRuntime
import com.gesaracino.cithara.library.sync.RefreshResult

/**
 * What the user reads after a pull-to-refresh that failed: one message bar, through
 * [ActionFeedback]. A successful refresh says nothing; it asks for the delivery of the changes that wait for a retry,
 * and so does one the server answered without a list (the section says that itself).
 *
 * The screens' view models outlive the fragment, so the failure callback they hold may run after
 * the view is gone: it passes the activity (or null), never a view.
 */
object RefreshFeedback {
    /** What a pull that the server answered also does (COR-34). Tests replace it, since the real one needs the application. */
    @Volatile
    @VisibleForTesting
    internal var onServerAnswered: () -> Unit = { LibraryRuntime.deliverNow() }

    /**
     * The text of a failed refresh: the offline sentence when the app is [offline] at that moment,
     * else the generic one. Pure.
     */
    @StringRes
    fun messageFor(offline: Boolean): Int =
        if (offline) R.string.offline_refresh else R.string.refresh_failed

    /**
     * What a pull that ended with [result] says on [activity]: DONE and NO_LIST nothing, OFFLINE the offline
     * sentence, FAILED the offline sentence when the app is offline at
     * that moment (see [failed]), else "Couldn't refresh".
     */
    @JvmStatic
    fun report(activity: Activity?, result: RefreshResult) {
        when (result) {
            // The server answered the person's pull: what waits for a retry is made due and sent, as after a reconnect
            // (a 502, 503, 504, 429 or redirect never takes the app offline, so no reconnect would send it).
            RefreshResult.DONE, RefreshResult.NO_LIST -> onServerAnswered()
            RefreshResult.OFFLINE -> ActionFeedback.show(activity, R.string.offline_refresh)
            // A pass that failed on a refused connection has just marked the app offline: say so.
            RefreshResult.FAILED -> failed(activity)
        }
    }

    /** Says that the refresh failed on [activity], reading the offline state from [OfflineNotice]. */
    @JvmStatic
    fun failed(activity: Activity?) {
        ActionFeedback.show(activity, messageFor(OfflineNotice.isOffline()))
    }
}
