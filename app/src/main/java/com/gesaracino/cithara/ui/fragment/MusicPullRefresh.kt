package com.gesaracino.cithara.ui.fragment

import android.os.Handler
import androidx.lifecycle.LiveData
import androidx.lifecycle.Observer
import com.gesaracino.cithara.core.network.ManualRefresh
import com.gesaracino.cithara.library.sync.RefreshResult
import java.util.function.BooleanSupplier
import java.util.function.Consumer
import java.util.function.LongSupplier

/**
 * The pull-to-refresh of the Music tab: what its spinner does and when the pull speaks. One
 * [onRefresh] per gesture; each is a generation, and only the current one may hide the spinner or
 * show a message (at most one message each). The result, the offline transition and the timer of an
 * older pull are ignored.
 *
 * - A pull that starts online runs the normal refresh with no time cap. If the app goes offline
 *   while it is in flight and nothing has been said, the spinner is hidden at once and the offline
 *   message shown once; the requests are not cancelled and the pull's own result, when it comes,
 *   does nothing.
 * - A pull that starts with a device network and the server marked unreachable is probed first
 *   ([probesFirst]), and its spinner is capped: it is gone 3 s after the finger was released (the
 *   hide starts 2.5 s after [onRefresh], leaving a frame-alignment margin). The
 *   probe is waited for until the hide has to start, not the usual 1.5 s.
 *   - Probe still pending at the deadline: spinner hidden and the offline message shown once (the
 *     quiet back-online refresh of `ManualRefresh` then runs without spinner or message).
 *   - Probe answered, refresh still running at the deadline: spinner hidden, no message; the
 *     result is reported once when it arrives.
 * - A pull without a device network answers offline at once; no timer is set.
 *
 * Main thread only.
 */
class MusicPullRefresh(
    private val handler: Handler,
    private val clock: LongSupplier,
    private val offline: LiveData<Boolean>,
    private val probesFirst: BooleanSupplier,
    private val starter: Starter,
    private val hideSpinner: Runnable,
    private val report: Consumer<RefreshResult>,
) {
    /** Starts the normal Music refresh; [onForcing] runs when the server may be asked, [onResult] with the one result. */
    fun interface Starter {
        fun start(waitMillis: Long, onForcing: Runnable, onResult: Consumer<RefreshResult>)
    }

    private var generation = 0
    private var spinnerVisible = false
    private var spoke = false
    private var forcing = false
    private var resultIn = false
    private var destroyed = false
    private var timer: Runnable? = null
    private var observer: Observer<Boolean>? = null

    /** The gesture was released and the spinner is in place: the pull starts. */
    fun onRefresh() {
        stopWatching()
        val gen = ++generation
        spinnerVisible = true
        spoke = false
        forcing = false
        resultIn = false

        val capped = probesFirst.asBoolean
        var waitMillis = ManualRefresh.PROBE_GRACE_MILLIS
        if (capped) {
            val release = clock.asLong - SETTLE_MILLIS
            val hideStart = release + CAP_MILLIS - HIDE_MILLIS - FRAME_MARGIN_MILLIS
            waitMillis = (hideStart - clock.asLong).coerceAtLeast(0L)
            val deadline = Runnable { onDeadline(gen) }
            timer = deadline
            handler.postDelayed(deadline, waitMillis)
        }
        watchOffline(gen)
        starter.start(waitMillis, { if (gen == generation) forcing = true }, { onResult(gen, it) })
    }

    /** The fragment's view is gone: release the observer and the timer and touch no view again. */
    fun onViewDestroyed() {
        destroyed = true
        spinnerVisible = false
        stopWatching()
    }

    private fun watchOffline(gen: Int) {
        var last: Boolean? = null
        val watcher = Observer<Boolean> { now ->
            val before = last
            last = now
            if (before == false && now == true) onWentOffline(gen)
        }
        observer = watcher
        offline.observeForever(watcher)
    }

    private fun onWentOffline(gen: Int) {
        if (gen != generation || spoke || resultIn) return
        speak(RefreshResult.OFFLINE)
    }

    private fun onDeadline(gen: Int) {
        if (gen != generation || !spinnerVisible) return
        if (forcing) {
            // The server answered the probe and the refresh is still running: it ends the pull later.
            hide()
        } else {
            speak(RefreshResult.OFFLINE)
        }
    }

    private fun onResult(gen: Int, result: RefreshResult) {
        if (gen != generation || spoke || resultIn) return
        resultIn = true
        speak(result)
    }

    /** The pull's one message; ends the pull's own watching. */
    private fun speak(result: RefreshResult) {
        spoke = true
        hide()
        stopWatching()
        report.accept(result)
    }

    private fun hide() {
        if (!spinnerVisible) return
        spinnerVisible = false
        if (!destroyed) hideSpinner.run()
    }

    private fun stopWatching() {
        timer?.let { handler.removeCallbacks(it) }
        timer = null
        observer?.let { offline.removeObserver(it) }
        observer = null
    }

    companion object {
        // From SwipeRefreshLayout 1.2.0 (verified in its bytecode): after the release the spinner
        // animates into place for 200 ms and only then calls onRefresh; setRefreshing(false) plays a
        // 150 ms scale-down. So the release is 200 ms before onRefresh, and a spinner that must be
        // gone 3 s after the release starts hiding at release + 3000 - 150 - FRAME_MARGIN_MILLIS.
        const val SETTLE_MILLIS = 200L
        const val HIDE_MILLIS = 150L
        const val CAP_MILLIS = 3_000L

        // Safety margin: the end of the settle animation (which calls onRefresh) and the hide
        // animation each land on the next display frame, so the real sequence runs a few tens of
        // milliseconds longer than 200 + 150. A run measured on an emulator took about 3.05 s
        // without this margin.
        const val FRAME_MARGIN_MILLIS = 150L
    }
}
