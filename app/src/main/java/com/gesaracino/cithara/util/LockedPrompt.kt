package com.gesaracino.cithara.util

import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import java.util.concurrent.atomic.AtomicBoolean

/** The pure decisions behind the "Unlock Cithara" dialog. */
internal fun shouldPromptUnlock(state: AccessState, requestedByOwnApp: Boolean): Boolean =
    state == AccessState.Locked && requestedByOwnApp

/**
 * Asks the main screen to show the unlock dialog. The playback service and the download buttons live
 * in the same process as the UI, so a plain in-process request is more robust than listening for the
 * session error on each of the screens' own controllers. Requests from Android Auto or other apps
 * never come here: they get the session error only.
 */
object LockedPrompt {
    private val pending = AtomicBoolean(false)
    private val _requests = MutableLiveData<Unit>()

    /** Fires when a request is made; read [consume] to know whether it is still unanswered. */
    val requests: LiveData<Unit> get() = _requests

    /** The app's own UI tried to play while locked. */
    @JvmStatic
    fun requestFromPlayback(ownController: Boolean) {
        if (shouldPromptUnlock(AppAccess.state(), ownController)) request()
    }

    /**
     * For the download buttons: true when downloads are locked, after asking for the dialog. The caller
     * then does nothing else, so no "Downloading" message follows a refusal.
     */
    @JvmStatic
    fun downloadBlocked(): Boolean {
        if (AppAccess.isDownloadAllowed()) return false
        request()
        return true
    }

    /**
     * For the screens' play entry points: true when playback is locked, after asking for the dialog. The
     * caller returns before touching the queue, so a refused tap replaces nothing and shows no
     * "Queue replaced" message.
     */
    @JvmStatic
    fun playbackBlocked(): Boolean = playbackBlocked(AppAccess.isPlaybackAllowed()) { request() }

    internal fun playbackBlocked(allowed: Boolean, ask: () -> Unit): Boolean {
        if (allowed) return false
        ask()
        return true
    }

    /** True once per request, and only while the app is still locked (the person may have bought since). */
    @JvmStatic
    fun consume(): Boolean = pending.getAndSet(false) && AppAccess.state() == AccessState.Locked

    private fun request() {
        pending.set(true)
        _requests.postValue(Unit)
    }
}
