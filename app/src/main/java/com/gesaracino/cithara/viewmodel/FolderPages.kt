package com.gesaracino.cithara.viewmodel

import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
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
        var running = false

        fun show(answer: T, list: Collection<*>) {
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
            if (!page.running && !page.state.hasActiveObservers()) iterator.remove()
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
        if (page.running) return
        page.running = true
        requester.request(
            id,
            { answer -> page.show(answer, itemsOf.apply(answer)) },
            { failed ->
                page.running = false
                page.failed.value = failed
                trim()
            },
        )
    }

    /**
     * Feed it every value of `OfflineMode.reconnectsLiveData()`. When the app comes back online, a page
     * on the screen whose last request failed is asked again, once; a page that loaded is left alone.
     */
    fun onReconnects(reconnects: Long) {
        if (!gate.backOnline(reconnects)) return
        for ((id, page) in pages.entries.toList()) {
            if (page.failed.value == true && !page.running && page.state.hasActiveObservers()) {
                page.failed.value = null
                load(id.ifEmpty { null })
            }
        }
    }

    companion object {
        const val DEFAULT_CAPACITY = 32
    }
}
