package com.gesaracino.cithara.ui.section

import androidx.lifecycle.LiveData
import androidx.lifecycle.MediatorLiveData
import androidx.lifecycle.MutableLiveData
import com.gesaracino.cithara.library.catalogue.CatalogueState

/**
 * The [SectionState] of one section, recomputed whenever its data, its load outcome or the offline
 * mode changes (so a section leaves [SectionState.UNAVAILABLE_OFFLINE] as soon as the app is back
 * online and the load that follows succeeds).
 *
 * @param data the items of the section; null until a load delivered something
 * @param loadFailed the outcome of the last load: null while none has finished, true when it
 *   failed, false when the server answered (also with an empty list)
 * @param isOffline offline mode (`NetworkGraph.offlineMode.isOfflineLiveData()`)
 * @param knownEmpty true when the last answer for this list was an empty one that is kept on the
 *   phone (so offline the section says "No content", not "nothing is saved"); null or false when
 *   that is not known. An HTTP cache answer never counts.
 *
 * A section that is still loading is [SectionState.LOADING]: no items delivered yet (also for a
 * section whose load cannot fail), or an empty list from the saved copy while the server has not
 * answered. Only an empty list after a finished load is [SectionState.EMPTY] ("No content"), so
 * a section never flashes "No content" before its items arrive. Offline nothing can load, and a
 * section without items is [SectionState.UNAVAILABLE_OFFLINE] at once.
 */
class SectionStateLiveData @JvmOverloads constructor(
    private val data: LiveData<out Collection<*>?>,
    private val loadFailed: LiveData<Boolean?>,
    private val isOffline: LiveData<Boolean>,
    private val knownEmpty: LiveData<Boolean>? = null,
) : MediatorLiveData<SectionState>() {
    init {
        addSource(data) { recompute() }
        addSource(loadFailed) { recompute() }
        addSource(isOffline) { recompute() }
        if (knownEmpty != null) addSource(knownEmpty) { recompute() }
    }

    private fun recompute() {
        val items = data.value
        val failed = loadFailed.value
        val offline = isOffline.value == true
        val empty = knownEmpty?.value == true
        val loading = !offline && failed != true && (items == null || (items.isEmpty() && failed == null))
        val state = if (loading) {
            SectionState.LOADING
        } else {
            SectionAvailability.decide(
                hasData = !items.isNullOrEmpty(),
                loadFailed = failed == true,
                isOffline = offline,
                knownEmpty = empty,
            )
        }
        if (value != state) value = state
    }

    companion object {
        /** Projects rows and outcome from the same transactional catalogue snapshot. */
        @JvmStatic
        fun catalogue(snapshot: LiveData<out CatalogueState<*>?>, isOffline: LiveData<Boolean>): LiveData<SectionState> =
            MediatorLiveData<SectionState>().apply {
                fun update() {
                    val current = snapshot.value
                    val offline = isOffline.value == true
                    val awaitingAnswer = current != null && current.serverId != null && current.rows.isEmpty() &&
                        current.lastSuccessAt == null && current.lastErrorCode == null
                    val next = if (!offline && (current == null || (!current.settled && current.rows.isEmpty()) || awaitingAnswer)) {
                        SectionState.LOADING
                    } else {
                        // Known empty: the server once answered (lastSuccessAt) with no rows and the last load did not fail.
                        val knownEmpty = current != null && current.rows.isEmpty() && current.lastSuccessAt != null && !current.loadFailed
                        SectionAvailability.decide(current?.rows?.isNotEmpty() == true, current?.loadFailed == true, offline, knownEmpty)
                    }
                    if (value != next) value = next
                }
                addSource(snapshot) { update() }
                addSource(isOffline) { update() }
            }

        /**
         * A section whose content is read only from the phone (Your top songs).
         * It never fails and never depends on the offline mode, so with no items it says
         * [SectionState.EMPTY] ("No content") online and offline alike, and never
         * [SectionState.UNAVAILABLE_OFFLINE]: nothing it shows could have come from the server.
         * Until the items arrive (null) it is [SectionState.LOADING].
         */
        @JvmStatic
        fun local(data: LiveData<out Collection<*>?>): SectionStateLiveData =
            SectionStateLiveData(data, MutableLiveData(false), MutableLiveData(false))
    }
}
