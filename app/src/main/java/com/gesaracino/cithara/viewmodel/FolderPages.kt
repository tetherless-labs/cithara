package com.gesaracino.cithara.viewmodel

import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import com.gesaracino.cithara.repository.ListAnswer
import com.gesaracino.cithara.repository.ListOutcome
import com.gesaracino.cithara.repository.NoListReason
import com.gesaracino.cithara.ui.section.ReconnectGate
import com.gesaracino.cithara.ui.section.SectionState
import com.gesaracino.cithara.ui.section.SectionStateLiveData
import java.util.function.Consumer
import java.util.function.Function

/**
 * What one folder browsing screen (the top level of a music folder, or a directory) holds per folder
 * id: the answer it loaded, the outcome of the last request, and the [SectionState] derived from them
 * and the offline mode (OUX-2.05). Kept by the view model, which outlives the fragment, so going back
 * to a parent shows what it loaded and a failed request never blanks it.
 *
 * Only the pages that were visited are held; the map is bounded ([capacity], oldest first, never one
 * that is being observed). Main thread only.
 *
 * @param itemsOf the list the state machine reads from an answer: an empty answer is "No content"
 * @param requester sends one request: calls `onAnswer` with the answer, if there is one, then
 *   `onOutcome` with whether the request failed
 */
class FolderPages<T : Any> @JvmOverloads constructor(
    private val isOffline: LiveData<Boolean>,
    reconnectsAtStart: Long,
    private val itemsOf: Function<T, Collection<*>>,
    private val requester: Requester<T>,
    private val capacity: Int = DEFAULT_CAPACITY,
) {
    /** The request of one page. */
    fun interface Requester<T> {
        fun request(id: String?, onAnswer: Consumer<T>, onOutcome: Consumer<Boolean>)
    }

    private class Page<T : Any>(isOffline: LiveData<Boolean>) {
        val data = MutableLiveData<T?>(null)
        private val items = MutableLiveData<Collection<*>?>(null)
        val failed = MutableLiveData<Boolean?>(null)
        val state = SectionStateLiveData(items, failed, isOffline)
        /** The number of the request sent last, of the one whose answer is shown, and how many have not ended. */
        var sent = 0
        var shown = 0
        var running = 0
        var pull: PullController? = null

        /** An older answer never takes the place of a newer one. */
        fun show(number: Int, answer: T, list: Collection<*>) {
            if (number < shown) return
            shown = number
            data.value = answer
            items.value = list
        }
    }

    private val gate = ReconnectGate(reconnectsAtStart)

    // Access order: the page asked for last is the newest.
    private val pages = LinkedHashMap<String, Page<T>>(16, 0.75f, true)

    /** Drops the oldest pages beyond [capacity]; one that is loading or on the screen stays. */
    private fun trim() {
        if (pages.size <= capacity) return
        val iterator = pages.entries.iterator()
        while (pages.size > capacity && iterator.hasNext()) {
            val page = iterator.next().value
            if (page.running == 0 && !page.state.hasActiveObservers()) iterator.remove()
        }
    }

    private fun page(id: String?): Page<T> = pages.getOrPut(id ?: "") { Page(isOffline) }

    /** The answer of the page; null until it was loaded. */
    fun data(id: String?): LiveData<T?> = page(id).data

    /** What the page shows. */
    fun state(id: String?): LiveData<SectionState> = page(id).state

    /** The outcome of the last request of the page (null until one ended, true when it failed). */
    fun loadFailed(id: String?): LiveData<Boolean?> = page(id).failed

    /**
     * Opens the page: asks the server, unless a request of this page is on its way. What the page
     * already holds stays shown while it asks; a failure then adds the notice, never blanks it.
     */
    fun load(id: String?) {
        val page = page(id)
        if (page.running > 0) return
        send(page, id, requester) { number -> Consumer { failed -> ended(page, number, failed) } }
    }

    /** True while a request of this page is on its way. */
    fun isLoading(id: String?): Boolean = page(id).running > 0

    /**
     * The pull to refresh of this page: one read that [from] sends, whatever else runs. It reports to the
     * [ListOutcome] it gets.
     */
    fun puller(id: String?, environment: PullEnvironment, from: Requester<T>): PullController {
        val page = page(id)
        return page.pull ?: PullController(
            listOf(PullPart(PULL_PART, { onEnded -> pull(id, from, onEnded) })),
            environment,
        ).also { page.pull = it }
    }

    private fun pull(id: String?, from: Requester<T>, onEnded: Consumer<PullEnd>) {
        val page = page(id)
        var why: NoListReason? = null
        send(page, id, from) { number ->
            ListOutcome({ why = it }) { answer ->
                ended(page, number, answer != ListAnswer.LIST)
                onEnded.accept(pullEndOf(answer, why))
            }
        }
    }

    private fun send(page: Page<T>, id: String?, from: Requester<T>, outcome: (Int) -> Consumer<Boolean>) {
        val number = ++page.sent
        page.running++
        from.request(id, { answer -> page.show(number, answer, itemsOf.apply(answer)) }, outcome(number))
    }

    /** Only the request sent last says whether the page's load failed. */
    private fun ended(page: Page<T>, number: Int, failed: Boolean) {
        page.running--
        if (number == page.sent) page.failed.value = failed
        trim()
    }

    /**
     * Feed it every value of `OfflineMode.reconnectsLiveData()`. When the app comes back online, a page
     * on the screen whose last request failed is asked again, once; a page that loaded is left alone, and
     * so is one that its pull is asking.
     */
    fun onReconnects(reconnects: Long) {
        if (!gate.backOnline(reconnects)) return
        for ((id, page) in pages.entries.toList()) {
            page.pull?.forgetProblem()
            if (page.failed.value == true && page.running == 0 && page.state.hasActiveObservers() &&
                page.pull?.covers(PULL_PART, reconnects) != true
            ) {
                page.failed.value = null
                load(id.ifEmpty { null })
            }
        }
    }

    /** The view model is cleared. */
    fun clear() {
        pages.values.forEach { it.pull?.clear() }
    }

    companion object {
        const val DEFAULT_CAPACITY = 32
        private const val PULL_PART = "folder"
    }
}
