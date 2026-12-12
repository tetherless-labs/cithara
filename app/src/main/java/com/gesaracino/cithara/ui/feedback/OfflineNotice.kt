package com.gesaracino.cithara.ui.feedback

import android.app.Activity
import android.view.View
import androidx.annotation.StringRes
import androidx.annotation.VisibleForTesting
import com.gesaracino.cithara.R
import com.gesaracino.cithara.core.network.ConnectionStatus
import com.gesaracino.cithara.core.network.NetworkGraph

/**
 * What the app says when the user does something that depends on the server while it is offline
 * (the state of the "Offline" chip, [com.gesaracino.cithara.core.network.OfflineMode]).
 *
 * - Playlists are created and changed offline like everything else: the change goes to the outbox
 *   and [QueuedActionText] picks what is said (success online, "saved on this device" offline,
 *   the sign-in text while the server wants one). Nothing is refused for being offline.
 * - A like is saved locally before delivery. [likeTapped] supplies callbacks that report a
 *   local save only after the transaction succeeds, or show a failure if it cannot be saved.
 *   Online a like says nothing (the toggle already shows it); offline or while a sign-in is
 *   needed it says it is kept on this phone.
 *
 * Messages go through [ActionFeedback].
 */
object OfflineNotice {
    /** The things the user can do that have something to say while offline. */
    enum class Kind { LIKE_ADDED, LIKE_REMOVED }

    /** Where "offline" comes from. Tests replace it, since the real one needs the application. */
    @Volatile
    @VisibleForTesting
    internal var offlineSource: () -> Boolean = { NetworkGraph.offlineMode.current() }

    /**
     * Whether the server refuses the saved credentials while the app is not offline (the sign-in
     * needed status). Tests replace it, since the real one needs the application.
     */
    @Volatile
    @VisibleForTesting
    internal var signInNeededSource: () -> Boolean = {
        try {
            NetworkGraph.offlineMode.currentStatus() == ConnectionStatus.SignInNeeded
        } catch (e: Exception) {
            false // no application yet (a plain JVM test): nothing to say
        }
    }

    /**
     * The problem of a server that answers badly (a 502, 503 or 504), or null. Tests replace it,
     * since the real one needs the application.
     */
    @Volatile
    @VisibleForTesting
    internal var serverProblemSource: () -> com.gesaracino.cithara.core.network.ServerProblem? = {
        try {
            // Nothing built means no evidence about the server yet: do not build the graph just to ask.
            if (!NetworkGraph.isOfflineModeBuilt()) null
            else (NetworkGraph.offlineMode.currentStatus() as? ConnectionStatus.ServerProblem)?.problem
        } catch (e: Exception) {
            null // no application yet (a plain JVM test): nothing to say
        }
    }

    /**
     * The text for [kind], or null when there is nothing to say (the app is online). Pure. While
     * [signInNeeded] a like says it is sent after the next sign-in, offline or not.
     */
    @StringRes
    fun messageFor(offline: Boolean, kind: Kind, signInNeeded: Boolean = false): Int? {
        if (signInNeeded && !offline) return R.string.sign_in_needed_saved
        if (!offline) return null
        return when (kind) {
            Kind.LIKE_ADDED -> R.string.offline_like_added
            Kind.LIKE_REMOVED -> R.string.offline_like_removed
        }
    }

    /**
     * The text for a change that was saved on this phone to be sent later: [saved], or, while the
     * server wants a new sign-in, the sentence that says it is sent after that. Pure.
     */
    @StringRes
    fun queuedMessageFor(signInNeeded: Boolean, @StringRes saved: Int): Int =
        if (signInNeeded) R.string.sign_in_needed_saved else saved

    /** [queuedMessageFor] with the sign-in state right now. */
    @JvmStatic
    @StringRes
    fun queuedMessage(@StringRes saved: Int): Int = queuedMessageFor(signInNeededSource(), saved)

    /** True while the app is offline, as the "Offline" chip shows it. */
    @JvmStatic
    fun isOffline(): Boolean = offlineSource()

    /** True while the server refuses the saved credentials and the app is not offline (the "Sign in needed" chip). */
    @JvmStatic
    fun isSignInNeeded(): Boolean = signInNeededSource()

    /** Returns feedback to invoke after the local favourite transaction finishes. */
    @JvmStatic
    fun likeTapped(activity: Activity?, liked: Boolean): Runnable =
        likeFeedback(
            { likeSavedMessage(isOffline(), liked)?.let { ActionFeedback.show(activity, it) } },
            { ActionFeedback.show(activity, R.string.favorite_save_failure) },
        )

    /** [likeTapped] for a bottom sheet that stays open: the message goes on the sheet's own window. */
    @JvmStatic
    fun likeTapped(inSheet: View, liked: Boolean): Runnable =
        likeFeedback(
            { likeSavedMessage(isOffline(), liked)?.let { ActionFeedback.showInSheet(inSheet, it) } },
            { ActionFeedback.showInSheet(inSheet, R.string.favorite_save_failure) },
        )

    private class LikeFeedback(private val saved: () -> Unit, private val failed: () -> Unit) : Runnable {
        override fun run() = saved()
        fun onFailure() = failed()
    }

    /** Called only after the local transaction has succeeded or failed. */
    @JvmStatic
    fun reportLikeResult(feedback: Runnable?, saved: Boolean) {
        if (saved) feedback?.run() else (feedback as? LikeFeedback)?.onFailure()
    }

    @VisibleForTesting
    internal fun likeFeedback(saved: () -> Unit, failed: () -> Unit): Runnable = LikeFeedback(saved, failed)

    /**
     * What a saved like says: nothing online (the toggle is the confirmation), the pending text
     * offline or while the server answers badly (as ratings do), the sign-in text while the server
     * wants one ([QueuedActionText] with no success text).
     */
    @VisibleForTesting
    internal fun likeSavedMessage(
        offline: Boolean,
        liked: Boolean,
        signInNeeded: Boolean = signInNeededSource(),
        serverProblem: com.gesaracino.cithara.core.network.ServerProblem? = serverProblemSource(),
    ): Int? {
        val status = when {
            offline -> ConnectionStatus.NoNetwork
            signInNeeded -> ConnectionStatus.SignInNeeded
            serverProblem != null -> ConnectionStatus.ServerProblem(serverProblem)
            else -> ConnectionStatus.Online
        }
        val pending = if (liked) R.string.offline_like_added else R.string.offline_like_removed
        return QueuedActionText.choose(status, 0, pending, R.string.sign_in_needed_saved).takeIf { it != 0 }
    }

    /** Says the like is kept on this phone, only when offline now or when the server wants a new sign-in. */
    @JvmStatic
    fun likeChangedOffline(activity: Activity?, liked: Boolean) {
        val message = messageFor(isOffline(), if (liked) Kind.LIKE_ADDED else Kind.LIKE_REMOVED, signInNeededSource()) ?: return
        ActionFeedback.show(activity, message)
    }

    /**
     * The same, for a bottom sheet that stays open after the tap: a snackbar on the sheet's own
     * window, since the one of the activity would be hidden behind it. [inSheet] is any view of the
     * sheet. A failure can arrive seconds later, after the sheet is gone: a view that is no longer
     * attached cannot hold a snackbar, so the message goes to its activity, and nowhere without one.
     */
    @JvmStatic
    fun likeChangedOffline(inSheet: View, liked: Boolean) {
        val message = messageFor(isOffline(), if (liked) Kind.LIKE_ADDED else Kind.LIKE_REMOVED, signInNeededSource()) ?: return
        ActionFeedback.showInSheet(inSheet, message)
    }
}
