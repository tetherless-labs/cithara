package com.gesaracino.cithara.library.rating

import androidx.lifecycle.LiveData
import com.gesaracino.cithara.core.coroutines.AppCoroutines
import com.gesaracino.cithara.core.coroutines.DefaultDispatcherProvider
import com.gesaracino.cithara.database.userstate.QueueRating
import com.gesaracino.cithara.library.sync.ServerChangeCounter
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * The plumbing shared by [QueueRatingProjection] and [SongRatingProjection]: a map of item id to the rating
 * to show, for the active server only. The map is kept on re-activation for the same server and change epoch;
 * it is emptied on first activation and whenever the server or its change/purge epoch differs, and a delivery
 * from a stale epoch or another server is dropped.
 */
internal fun serverScopedRatings(
    changes: ServerChangeCounter,
    active: StateFlow<String?>,
    current: () -> String?,
    rows: (String) -> Flow<List<QueueRating>>,
): LiveData<Map<String, Int?>> = object : LiveData<Map<String, Int?>>() {
    private var job: Job? = null
    /** The (server, epoch) the current value was delivered for; null when the value is the empty placeholder. */
    private var deliveredFor: Pair<String, Long>? = null

    /** Clears to the empty map unless the value on show was delivered for this very server and epoch. */
    private fun clearUnlessSame(server: String?) {
        val same = server != null && value != null && deliveredFor == (server to changes.current(server))
        if (!same) {
            deliveredFor = null
            value = emptyMap()
        }
    }

    override fun onActive() {
        clearUnlessSame(active.value)
        job = AppCoroutines.applicationScope.launch(DefaultDispatcherProvider.main) {
            combine(active, changes.counts, changes.purgeStarts, changes.purgeCompletions) { server, _, _, _ -> server }
                .collectLatest { server ->
                    clearUnlessSame(server)
                    if (server == null) return@collectLatest
                    val epoch = changes.current(server)
                    rows(server).collect { list ->
                        val ratings = list.associate { it.id to it.rating }
                        changes.deliverIfCurrent(server, epoch) {
                            if (current() == server) {
                                value = ratings
                                deliveredFor = server to epoch
                            }
                        }
                    }
                }
        }
    }
    override fun onInactive() {
        job?.cancel()
        job = null
    }
}
