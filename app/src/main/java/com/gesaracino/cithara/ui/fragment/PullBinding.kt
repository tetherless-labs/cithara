package com.gesaracino.cithara.ui.fragment

import android.os.Handler
import android.os.Looper
import androidx.annotation.StringRes
import androidx.fragment.app.Fragment
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LiveData
import androidx.lifecycle.MediatorLiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.map
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import com.gesaracino.cithara.R
import com.gesaracino.cithara.core.network.NetworkGraph
import com.gesaracino.cithara.ui.feedback.ActionFeedback
import com.gesaracino.cithara.viewmodel.PullController
import com.gesaracino.cithara.viewmodel.PullMessage
import com.gesaracino.cithara.viewmodel.PullState

/**
 * Binds a screen's [PullController] to its view: the spinner and the message bar are drawn from what it says (the
 * fragment's refresh listener hands the gesture to it). The bar is taken away when the message is: a new pull, the
 * return of the network, the user leaving the screen. A message counts as seen when its bar has gone by itself or by a
 * tap; a bar that only lost its view (rotation) is shown again on the new one.
 *
 * A screen with nothing saved says what happened in its own page, with "Try again": the bar is then silent, until the
 * screen shows content. What the page said and is out of date is not said later.
 *
 * It also tells the controller when the user left the screen: the view was destroyed for another destination, or another
 * page of the pager was selected. A rotation and the app going to the background are not leaving.
 */
object PullBinding {
    /**
     * The one way a screen connects its pull: it sets the gesture's listener, draws the spinner and the message bar, and
     * tells the controller when the user left. Call it from `onViewCreated`. No screen sets a refresh listener itself.
     *
     * @param pagerPage true for a page of a pager: selecting another page only pauses its fragment
     * @param pageSpeaks true while the page itself says what happened; no bar before it has a value. Observed after what
     *   the screen's views observe, so a screen binds its pull after its views.
     * @param pull the gesture's action, when the screen does more than ask its controller
     * @param spinner what the spinner shows, when it is also the screen's loading sign; every value is applied, also an
     *   unchanged one, because the gesture starts the spinner by itself
     * @param network changes when the device's network does
     */
    @JvmStatic
    @JvmOverloads
    fun bind(
        fragment: Fragment,
        swipeRefresh: SwipeRefreshLayout,
        controller: PullController,
        pagerPage: Boolean,
        pageSpeaks: LiveData<Boolean> = MutableLiveData(false),
        pull: Runnable = Runnable { controller.pull() },
        spinner: LiveData<Boolean> = controller.state.map { it.spinner },
        network: LiveData<*> = networkChanges(),
    ) {
        swipeRefresh.setOnRefreshListener { pull.run() }
        val owner = fragment.viewLifecycleOwner
        val view = PullView(fragment, controller, pagerPage, pageSpeaks)
        var shownSpinner = false
        var shownPull: Int? = null
        spinner.observe(owner) { spinning ->
            val running = controller.state.value?.pull
            // The widget reports a gesture 200 ms after the release, and being told "off" in between drops it: "off" is
            // told only when the spinner was on for this pull, or for a pull that is new.
            if (spinning || shownSpinner || running != shownPull) swipeRefresh.isRefreshing = spinning
            shownSpinner = spinning
            shownPull = running
        }
        controller.state.observe(owner) { view.render(it) }
        pageSpeaks.observe(owner) { controller.state.value?.let { view.render(it) } }
        network.observe(owner) { controller.checkNetwork() }
        owner.lifecycle.addObserver(view)
    }

    /**
     * The offline status follows the device's network, but keeps only its latest value: a loss and a return before the
     * main thread looked leave it unchanged. The count of reconnects, taken where the network is written, still rises then,
     * unless the server is marked unreachable.
     */
    @JvmStatic
    fun networkChanges(): LiveData<*> = MediatorLiveData<Unit>().apply {
        val offlineMode = NetworkGraph.offlineMode
        addSource(offlineMode.statusLiveData()) { value = Unit }
        addSource(offlineMode.reconnectsLiveData()) { value = Unit }
    }

    private class PullView(
        private val fragment: Fragment,
        private val controller: PullController,
        private val pagerPage: Boolean,
        private val pageSpeaks: LiveData<Boolean>,
    ) : DefaultLifecycleObserver {
        /** The message is left to the page. */
        private var held = false
        /** The bar on screen, or being put there: its identity, and what takes it away. */
        private var bar: Any? = null
        private var handle: ActionFeedback.Handle? = null

        /** A message is shown only on the screen the user looks at. */
        fun render(state: PullState) {
            val message = state.message
            val speaks = pageSpeaks.value
            if (message == null) {
                held = false
                takeAway()
            } else if (speaks == true) {
                held = true
                takeAway()
            } else if (held && state.problem == null) {
                // The page's words are out of date (a reconnect): the bar does not say them afterwards.
                held = false
                controller.messageShown()
            } else if (speaks == false && bar == null &&
                fragment.viewLifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
            ) {
                say(message)
            }
        }

        private fun say(message: PullMessage) {
            val activity = fragment.activity ?: return
            val shown = Any()
            bar = shown
            val gone = Runnable {
                // Not for a bar that was taken away here: its message is over already, or waits for a new view.
                if (bar === shown) {
                    bar = null
                    handle = null
                    controller.messageShown()
                }
            }
            val taken = ActionFeedback.showWithHandle(
                activity,
                activity.getText(message.barText),
                if (message.offersRetry) R.string.offline_sheet_try_again else 0,
                if (message.offersRetry) Runnable { controller.retry() } else null,
                gone,
            )
            if (bar === shown) handle = taken
        }

        private fun takeAway() {
            val shown = handle
            bar = null
            handle = null
            shown?.dismiss()
        }

        override fun onResume(owner: LifecycleOwner) {
            controller.checkScope()
            // Looked at before anything is shown again: the network may have returned unnoticed.
            controller.checkNetwork()
            controller.state.value?.let { render(it) }
        }

        override fun onPause(owner: LifecycleOwner) {
            if (!pagerPage) return
            // Looked at after the pause: another page leaves the activity resumed; a rotation or the background does not.
            Handler(Looper.getMainLooper()).post {
                val activity = fragment.activity ?: return@post
                if (owner.lifecycle.currentState == Lifecycle.State.STARTED &&
                    activity.lifecycle.currentState == Lifecycle.State.RESUMED
                ) {
                    controller.leave()
                }
            }
        }

        override fun onDestroy(owner: LifecycleOwner) {
            // The bar is in the activity's window and would outlive this screen.
            takeAway()
            val activity = fragment.activity ?: return
            if (activity.isChangingConfigurations) return
            // A stopped activity that is destroyed and built again is the background, not the user leaving.
            if (activity.isFinishing || activity.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) controller.leave()
        }
    }
}

/** What an empty page says happened. */
internal val PullMessage.titleText: Int
    @StringRes get() = when (this) {
        PullMessage.NO_CONNECTION -> R.string.offline_sheet_network_title
        PullMessage.UNREACHABLE -> R.string.pull_unreachable_title
        PullMessage.HOST_NOT_FOUND -> R.string.offline_sheet_host_title_no_server
        PullMessage.CERTIFICATE -> R.string.offline_sheet_tls_title_no_server
        PullMessage.NO_ANSWER -> R.string.offline_sheet_server_title_no_server
        PullMessage.PARTLY -> R.string.pull_partial_title
        PullMessage.FAILED -> R.string.section_update_failed
        PullMessage.LIBRARY_BUSY -> R.string.pull_scanning_title
    }

/** What the message bar says: the same words, but for the library that is changing, which says what to do. */
internal val PullMessage.barText: Int
    @StringRes get() = if (this == PullMessage.LIBRARY_BUSY) R.string.pull_scanning_body else titleText

/** As [titleText]; 0 when there is nothing to say. */
internal val PullMessage?.emptyStateText: Int
    @StringRes get() = this?.titleText ?: 0
