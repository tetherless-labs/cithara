package com.gesaracino.cithara.core.search

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Decides what the suggestion list shows while the user types.
 *
 * - An empty field is [SuggestionState.Recent]; one character is [SuggestionState.TooShort].
 * - From two characters, the request waits [debounceMs] after the last change: a change inside the
 *   pause drops the pending request, so one pause in typing is one request.
 * - A request that is already running when the text changes is cancelled, and an answer that still
 *   arrives for an older text is ignored: only the latest text ever reaches [onState].
 * - Offline ([isOffline]) answers with [SuggestionState.Offline] without a request, carrying what
 *   [offlineItems] knows locally (the matching saved playlists).
 *
 * Call it from one thread, the one of [scope]'s dispatcher (the main thread in the app).
 *
 * @param fetch the suggestions for a trimmed query, or null when the request failed
 * @param offlineItems the suggestions that need no server, for a trimmed query
 */
class SearchSuggestionController(
    private val scope: CoroutineScope,
    private val isOffline: () -> Boolean,
    private val fetch: suspend (String) -> List<SearchSuggestion>?,
    private val onState: (SuggestionState) -> Unit,
    private val debounceMs: Long = DEBOUNCE_MS,
    private val offlineItems: suspend (String) -> List<SearchSuggestion> = { emptyList() },
) {
    private var job: Job? = null
    private var generation = 0

    fun onQueryChanged(text: String) {
        job?.cancel()
        job = null
        val mine = ++generation
        val query = text.trim()
        when {
            query.isEmpty() -> onState(SuggestionState.Recent)
            query.length < MIN_LENGTH -> onState(SuggestionState.TooShort)
            else -> {
                onState(SuggestionState.Searching(query))
                job = scope.launch {
                    delay(debounceMs)
                    if (isOffline()) {
                        val local = try {
                            offlineItems(query)
                        } catch (e: kotlinx.coroutines.CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            emptyList()
                        }
                        deliver(mine, SuggestionState.Offline(local))
                        return@launch
                    }
                    val items = try {
                        fetch(query)
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        null
                    }
                    deliver(
                        mine,
                        when {
                            items == null -> SuggestionState.Error
                            items.isEmpty() -> SuggestionState.NoResults(query)
                            else -> SuggestionState.Results(query, items)
                        },
                    )
                }
            }
        }
    }

    /** Drops the pending or running request. */
    fun cancel() {
        job?.cancel()
        job = null
        generation++
    }

    private fun deliver(forGeneration: Int, state: SuggestionState) {
        if (forGeneration == generation) onState(state)
    }

    companion object {
        const val DEBOUNCE_MS = 300L
        const val MIN_LENGTH = 2
    }
}
