package com.gesaracino.cithara.ui.components

import android.os.Handler
import android.os.Looper
import android.view.View
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LiveData
import androidx.lifecycle.Observer
import com.gesaracino.cithara.library.server.SignedInAccount
import com.gesaracino.cithara.subsonic.models.Child
import com.gesaracino.cithara.subsonic.models.PlayQueue
import com.gesaracino.cithara.util.Constants

/**
 * The "resume the saved queue" button of the mini player.
 *
 * The button is shown when the server's saved queue arrives (once, from [queue]), and it is hidden
 * [visibleMs] after it was **shown and the screen is resumed** ([lifecycle] is the view's): the time
 * is counted from the answer, not from the creation of the screen, and when the answer comes while
 * the activity is still launching it starts at ON_RESUME, so a slow answer or a slow start (5 s and
 * more on Android 7) still gives the user the whole time to see it. A tap starts the queue and hides the button, a long press hides it, [cancel] hides
 * nothing but removes the observer and the pending hide, so no callback can touch the view after the
 * screen is gone.
 *
 * @param lifecycle the lifecycle of the view that owns [button] (the fragment's view lifecycle).
 * @param queue the answer of one request to the server, made by the caller (one request per setup).
 * @param isRemoteActive true while a LAN remote session controls another device: nothing is offered.
 * @param onResume starts [entries] at [index] from [startPositionMs].
 * @param handler the handler of the hide; injectable so a test can drive it with a looper.
 */
class SavedQueueOffer @JvmOverloads constructor(
    private val button: View,
    private val lifecycle: Lifecycle,
    private val queue: LiveData<PlayQueue?>,
    private val isRemoteActive: () -> Boolean,
    private val onResume: OnResume,
    private val visibleMs: Long = Constants.LOAD_BUTTON_VISIBLE_MS,
    private val handler: Handler = Handler(Looper.getMainLooper()),
) {
    /** Starts the saved queue (a named type so the Java fragment can pass a lambda). */
    fun interface OnResume {
        fun resume(entries: @JvmSuppressWildcards List<Child>, index: Int, startPositionMs: Long)
    }

    private var cancelled = false
    private var started = false
    private var askedBy: SignedInAccount? = null

    private val hide = Runnable { button.visibility = View.GONE }

    private val observer = Observer<PlayQueue?> { onAnswer(it) }

    private var waitingForResume = false

    private val resumeObserver = LifecycleEventObserver { _, event ->
        if (event == Lifecycle.Event.ON_RESUME) {
            stopWaitingForResume()
            if (!cancelled) {
                handler.removeCallbacks(hide)
                handler.postDelayed(hide, visibleMs)
            }
        }
    }

    /** Starts listening for the answer. Does nothing when called again or after [cancel]. */
    fun start() {
        if (started || cancelled) return
        started = true
        askedBy = SignedInAccount.current()
        button.setOnLongClickListener {
            hideNow()
            true
        }
        queue.observeForever(observer)
    }

    /** Stops listening and removes the pending hide. Call it when the view is destroyed. */
    fun cancel() {
        cancelled = true
        queue.removeObserver(observer)
        stopWaitingForResume()
        handler.removeCallbacks(hide)
    }

    private fun onAnswer(playQueue: PlayQueue?) {
        // One answer is all there is: take the observer off the LiveData it observes.
        queue.removeObserver(observer)
        if (cancelled || isRemoteActive()) return

        val entries = playQueue?.entries
        if (playQueue == null || entries.isNullOrEmpty()) {
            hideNow()
            button.setOnClickListener(null)
            return
        }
        val index = entries.indexOfFirst { it.id == playQueue.current }
        if (index == -1) return

        button.visibility = View.VISIBLE
        button.setOnClickListener {
            // An answer that arrives after a change of account is for the account that asked, and is dropped.
            if (SignedInAccount.isInUse(askedBy)) onResume.resume(entries, index, playQueue.position ?: 0L)
            hideNow()
        }
        // The time to see it starts when it is visible and the screen is resumed: on a slow start
        // the answer can come while the activity is still launching, and nobody can see the button yet.
        stopWaitingForResume()
        handler.removeCallbacks(hide)
        if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
            handler.postDelayed(hide, visibleMs)
        } else {
            waitingForResume = true
            lifecycle.addObserver(resumeObserver)
        }
    }

    private fun stopWaitingForResume() {
        if (!waitingForResume) return
        waitingForResume = false
        lifecycle.removeObserver(resumeObserver)
    }

    private fun hideNow() {
        stopWaitingForResume()
        handler.removeCallbacks(hide)
        button.visibility = View.GONE
    }
}
