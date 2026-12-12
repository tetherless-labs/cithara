package com.gesaracino.cithara.viewmodel

import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.Observer
import com.gesaracino.cithara.library.remote.RemoteError
import com.gesaracino.cithara.library.sync.SyncOutcome
import java.util.function.BooleanSupplier
import java.util.function.Consumer

/**
 * What a pull-to-refresh of a detail page (album, artist) makes of the outcome of its forced
 * refresh, and how the page's extra requests (notes, biography, top songs) are fed again.
 */
internal object PageRefresh {
    private const val NOT_FOUND = 70

    /**
     * True when the user is told that the refresh failed.
     *
     * - `Success`: no, the page updates by itself through the flow it observes.
     * - `Skipped`: no, nothing was asked of the server (no session, the kill switch, a server that
     *   is gone, a pass that was cancelled).
     * - `Failed` with Subsonic error 70: no, the server answered that the item is gone. The
     *   repository flagged it as removed and the page already handles that state.
     * - any other `Failed`: yes.
     */
    @JvmStatic
    fun isAnnouncedFailure(outcome: SyncOutcome): Boolean =
        outcome is SyncOutcome.Failed && !outcome.error.isNotFound()

    /**
     * Gives the answer of a repository call that posts nothing when it fails to [target], the
     * LiveData a page already observes: the first value [fresh] gets replaces the one in [target],
     * and a call that fails leaves [target] as it is. A `null` value is the "no answer yet" of a
     * LiveData that starts with one and is never forwarded. The answer is dropped when [stillShown]
     * says the page it was for is gone. Main thread only.
     *
     * Nothing is left behind: the observer removes itself on the answer, and a call that never
     * answers leaves it on [fresh] alone, which only the pending call refers to.
     */
    @JvmStatic
    fun <T> forwardAnswer(fresh: LiveData<T>, target: MutableLiveData<T>, stillShown: BooleanSupplier) {
        forwardAnswer(fresh, target, stillShown) { }
    }

    /**
     * As above, and [onAnswer] gets the answer first, whether or not the page it was for is still
     * shown (an answer is worth saving even when the user has gone on to another artist).
     */
    @JvmStatic
    fun <T> forwardAnswer(fresh: LiveData<T>, target: MutableLiveData<T>, stillShown: BooleanSupplier, onAnswer: Consumer<T>) {
        forwardAnswer(fresh, target, stillShown, onAnswer, Consumer { it.run() })
    }

    @JvmStatic
    fun <T> forwardAnswer(fresh: LiveData<T>, target: MutableLiveData<T>, stillShown: BooleanSupplier, onAnswer: Consumer<T>, deliver: Consumer<Runnable>) {
        fresh.observeForever(object : Observer<T> {
            override fun onChanged(value: T) {
                if (value == null) return
                fresh.removeObserver(this)
                deliver.accept(Runnable {
                    onAnswer.accept(value)
                    if (stillShown.asBoolean) target.value = value
                })
            }
        })
    }

    private fun RemoteError.isNotFound(): Boolean = this is RemoteError.Subsonic && subsonicCode == NOT_FOUND
}
