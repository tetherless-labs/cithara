package com.gesaracino.cithara.viewmodel

import android.os.Handler
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LiveData
import androidx.lifecycle.Observer
import androidx.lifecycle.distinctUntilChanged
import androidx.lifecycle.map
import org.mockito.Mockito.mock
import java.util.function.Consumer

/** What a pull needs, for a test that does not look at time: by default the device has a network. */
internal fun pullEnvironment(
    hasNetwork: () -> Boolean = { true },
    account: () -> Any? = { "account" },
    serverAnswered: () -> Unit = {},
    reconnects: () -> Long = { 0L },
) = PullEnvironment(mock(Handler::class.java), { 0L }, { hasNetwork() }, { account() }, { serverAnswered() }, { reconnects() })

/** What a pull ended with, over all its parts. */
enum class PullResult { DONE, NO_LIST, OFFLINE, FAILED }

/** Any failure, else any part not sent, else any without a list, else done. */
private fun combined(results: List<PullResult>) =
    listOf(PullResult.FAILED, PullResult.OFFLINE, PullResult.NO_LIST).firstOrNull { it in results } ?: PullResult.DONE

/**
 * Pulls, and once no part runs tells [onResult] what the parts ended with, as one [PullResult]: DONE every list came,
 * NO_LIST the server answered without one, OFFLINE nothing could be sent, FAILED anything else.
 */
internal fun PullController.pullAndReport(onResult: Consumer<PullResult>) {
    pull()
    var told = false
    val observer = object : Observer<PullState> {
        override fun onChanged(value: PullState) {
            if (told || value.running) return
            told = true
            state.removeObserver(this)
            onResult.accept(
                combined(
                    ends.values.map {
                        when (it) {
                            PullEnd.Success, PullEnd.Void -> PullResult.DONE
                            PullEnd.NoList -> PullResult.NO_LIST
                            PullEnd.NoNetwork -> PullResult.OFFLINE
                            else -> PullResult.FAILED
                        }
                    },
                ),
            )
        }
    }
    state.observeForever(observer)
}

/** A pull as a test of one screen makes it: [onFailed] runs once if it ends with something to say. */
internal fun PullController.refresh(onFailed: (() -> Unit)?) {
    if (state.value?.running == true) pull() else pullAndReport { if (it != PullResult.DONE) onFailed?.invoke() }
}

internal val PullController.spinning: Boolean get() = state.value?.spinner == true

internal fun PullController.spinnerChanges(): LiveData<Boolean> = state.map { it.spinner }.distinctUntilChanged()

/** The Music tab's pull as its gesture makes it, telling once what it ended with. */
internal fun HomeViewModel.refreshAll(owner: LifecycleOwner, onResult: (PullResult) -> Unit) {
    refreshDeviceSections(owner)
    pull.pullAndReport { onResult(it) }
}
