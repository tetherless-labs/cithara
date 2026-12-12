package com.gesaracino.cithara.core.search

import com.gesaracino.cithara.ui.section.ReconnectGate
import com.gesaracino.cithara.subsonic.models.Child
import com.gesaracino.cithara.subsonic.models.Playlist
import com.gesaracino.cithara.subsonic.models.SearchResult3
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Runs the full search of the results page and keeps its last answer, so the page can be built
 * again (back from an album, rotation) without a new request: the screen reads [state], [filter]
 * and [scrollY] and renders them as they were.
 *
 * - [search] replaces the answer; only the latest query ever reaches [onState].
 * - Offline ([isOffline]) sends no request: it answers from [savedMatches] and the saved playlists
 *   ([ResultsState.Loaded] with `savedOnly`, or [ResultsState.Offline] when nothing matches). An
 *   online request that fails is [ResultsState.Failed].
 * - [onReconnects] runs the query again after a reconnect when the answer was not the server's.
 * - [clear] drops the answer and the page goes back to [ResultsState.Idle].
 *
 * Call it from one thread, the one of [scope]'s dispatcher (the main thread in the app).
 *
 * @param fetch the `search3` answer for a trimmed query, or null when the request failed
 * @param savedPlaylists the playlists of the user (local, so they also answer offline)
 */
class SearchResultsController(
    private val scope: CoroutineScope,
    private val isOffline: () -> Boolean,
    private val fetch: suspend (String) -> SearchResult3?,
    private val savedPlaylists: suspend () -> List<Playlist>,
    private val onState: (ResultsState) -> Unit,
    private val fetchAllSongs: suspend (String) -> List<Child> = { emptyList() },
    private val savedMatches: suspend (String) -> SavedMatches = { SavedMatches.EMPTY },
    reconnectsAtStart: Long = 0,
) {
    private val reconnectGate = ReconnectGate(reconnectsAtStart)
    private var job: Job? = null
    private var playAllJob: Job? = null
    private var generation = 0

    var state: ResultsState = ResultsState.Idle
        private set

    /** The chip the user picked. */
    var filter: SearchFilter = SearchFilter.ALL
        private set

    /** The scroll position of the results, as the screen last reported it. */
    var scrollY: Int = 0
        private set

    fun search(text: String) = startSearch(text, resetPosition = true)

    fun refresh(text: String) = startSearch(text, resetPosition = false)

    private fun startSearch(text: String, resetPosition: Boolean) {
        val query = text.trim()
        job?.cancel()
        playAllJob?.cancel()
        val mine = ++generation
        if (resetPosition) {
            filter = SearchFilter.ALL
            scrollY = 0
        }
        if (query.isEmpty()) {
            publish(ResultsState.Idle)
            return
        }
        publish(ResultsState.Loading(query))
        job = scope.launch {
            val saved = try {
                savedPlaylists()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                emptyList()
            }
            if (isOffline()) {
                val matches = try {
                    savedMatches(query)
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    SavedMatches.EMPTY
                }
                if (mine != generation) return@launch
                val found = SearchResults.saved(query, matches, saved)
                publish(if (found.isEmpty()) ResultsState.Offline(query) else ResultsState.Loaded(found))
                return@launch
            }
            val result = try {
                fetch(query)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            }
            if (mine != generation) return@launch
            publish(
                if (result == null) {
                    ResultsState.Failed(query, PlaylistMatcher.match(saved, query, SearchResults.MAX_PLAYLISTS))
                } else {
                    ResultsState.Loaded(SearchResults.of(query, result, saved))
                },
            )
        }
    }

    /**
     * Feed it every value of `OfflineMode.reconnectsLiveData()`. After a counted reconnect the last
     * query is run again, in place (no reset of the chip or the scroll), when what is shown does not
     * come from the server: [ResultsState.Offline], [ResultsState.Failed], or a [ResultsState.Loaded]
     * answer that was built offline from the phone. A server answer is left alone. A search in
     * progress is not interrupted.
     */
    fun onReconnects(reconnects: Long) {
        if (!reconnectGate.backOnline(reconnects)) return
        when (val shown = state) {
            is ResultsState.Offline -> refresh(shown.query)
            is ResultsState.Failed -> refresh(shown.query)
            is ResultsState.Loaded -> if (shown.results.savedOnly) refresh(shown.results.query)
            else -> Unit
        }
    }

    /**
     * Collects every song that matches [query], not only the ones the page lists, and hands them to
     * [onSongs] (empty when none could be fetched). A newer call, a new search, [clear] and
     * [cancel] drop a collection that is still running, and then [onSongs] is not called.
     */
    fun playAll(query: String, onSongs: (List<Child>) -> Unit) {
        playAllJob?.cancel()
        // The page shows what the phone holds (`savedOnly`): those are the songs to play, and asking the
        // server for the rest would wait on a server that is not answering (P3-A-03).
        val shown = state
        if (shown is ResultsState.Loaded && shown.results.savedOnly && shown.results.query == query) {
            onSongs(shown.results.songs)
            return
        }
        playAllJob = scope.launch {
            val songs = try {
                fetchAllSongs(query)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                emptyList()
            }
            onSongs(songs)
        }
    }

    /** The query was cleared: back to the empty page. */
    fun clear() {
        job?.cancel()
        job = null
        playAllJob?.cancel()
        playAllJob = null
        generation++
        filter = SearchFilter.ALL
        scrollY = 0
        publish(ResultsState.Idle)
    }

    fun selectFilter(selected: SearchFilter) {
        if (filter == selected) return
        filter = selected
        scrollY = 0
    }

    fun rememberScroll(y: Int) {
        scrollY = y
    }

    /** Drops the pending or running request. */
    fun cancel() {
        job?.cancel()
        job = null
        playAllJob?.cancel()
        playAllJob = null
        generation++
    }

    private fun publish(next: ResultsState) {
        state = next
        onState(next)
    }
}
