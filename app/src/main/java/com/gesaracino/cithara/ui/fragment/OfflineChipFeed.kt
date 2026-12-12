package com.gesaracino.cithara.ui.fragment

import android.os.Handler
import android.os.Looper
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import com.gesaracino.cithara.core.network.ConnectionStatus
import com.gesaracino.cithara.core.network.NetworkGraph
import java.util.function.Consumer

/**
 * The debounced chip status, one for the whole process: every toolbar view observes the same
 * [chip], so a new screen gets the current value at once (an outage older than the delay shows the
 * chip immediately; a younger one waits only the remainder) and nothing flickers on navigation.
 *
 * The value is the status to show, or null when the chip is hidden (see [OfflineChipDebounce]).
 * It permanently observes [source] from the first use on, which must be on the main thread. It
 * adds no connectivity observer of its own: [source] is `OfflineMode.statusLiveData()`.
 */
class OfflineChipFeed(
    source: LiveData<ConnectionStatus>,
    delayMillis: Long = OfflineChipDebounce.DELAY_MILLIS,
    handler: Handler = Handler(Looper.getMainLooper()),
) {
    private val chip = MutableLiveData<ConnectionStatus?>(null)

    private val debounce = OfflineChipDebounce(Consumer { chip.value = it }, delayMillis, handler)

    init {
        source.observeForever { status -> if (status != null) debounce.onStatus(status) }
    }

    /** The status to show on the chip, or null when it is hidden. */
    fun chip(): LiveData<ConnectionStatus?> = chip

    companion object {
        /** Built on first use (by a toolbar), never at app start. */
        @JvmStatic
        val shared: OfflineChipFeed by lazy { OfflineChipFeed(NetworkGraph.offlineMode.statusLiveData()) }
    }
}
