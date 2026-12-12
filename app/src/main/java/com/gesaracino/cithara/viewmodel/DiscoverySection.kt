package com.gesaracino.cithara.viewmodel

import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import com.gesaracino.cithara.library.songlist.SavedSongListStore
import com.gesaracino.cithara.library.sync.RefreshResult
import com.gesaracino.cithara.subsonic.models.Child
import com.gesaracino.cithara.ui.section.SectionStateLiveData
import java.util.concurrent.TimeUnit
import java.util.function.Consumer
import java.util.function.Function
import java.util.function.Supplier

/**
 * Home's Discovery section (AOS-11), stale-while-revalidate for random content.
 *
 * - **The data** is the last random pick the section showed, saved per server and music folder
 *   ([SavedSongListStore], key [SavedSongListStore.discoveryKey]). It is shown at once.
 * - **The request** is a new random pick. It is asked of the server only when nothing is saved for
 *   the active server and folder, or when the saved pick is older than [maxAgeMillis] (the hour of
 *   the other Home rows), so opening Home does not swap the songs every time. When it arrives it
 *   replaces the pick on screen and is saved. A pull to refresh ([refresh]) always asks.
 * - **A failure** keeps the pick on screen: the state is section 6 ([SectionStateLiveData]), data
 *   with "Couldn't update" online and data alone offline. A server without the operation answered
 *   with no songs (the repository reports it so): the section is "No content", not a failure.
 * - **A late result is dropped.** Every load has a number, and a folder change ([clear]) takes a
 *   new one: a saved copy that is read, or an answer that arrives, after a newer load began or
 *   after the folder or the active server changed touches nothing. An answer is saved under the
 *   server and folder it was asked of.
 *
 * Main thread only.
 *
 * @param request asks the server for a random pick with the reporting overload of
 *   `SongRepository.getRandomSample`: it posts the songs and then reports the outcome, and a
 *   failed call posts nothing
 * @param store the saved picks, resolved when first used (nothing touches the library at set-up)
 * @param folderScope the music folder the pick is for (`SyncScopes.folder` of the active one),
 *   read when a load starts
 * @param maxAgeMillis how old a saved pick may be before a new one is asked
 */
class DiscoverySection @JvmOverloads constructor(
    private val request: Function<Consumer<Boolean>, LiveData<List<Child>>>,
    private val store: Supplier<SavedSongListStore>,
    private val folderScope: Supplier<String>,
    private val isOffline: LiveData<Boolean>,
    private val clock: () -> Long = System::currentTimeMillis,
    private val maxAgeMillis: Long = TimeUnit.HOURS.toMillis(1),
) {
    private val shown = MutableLiveData<List<Child>?>(null)

    // Null until a load ended (or a fresh saved pick was shown), true when it failed, false when answered.
    private val failed = MutableLiveData<Boolean?>(null)

    // The number of the load that started last; a folder change takes a new one too.
    private var loadNumber = 0

    /** The pick on screen: null until one was delivered (saved or new). */
    val items: LiveData<List<Child>?> = shown

    val state = SectionStateLiveData(shown, failed, isOffline)

    /** Whether the last load failed: what the reconnect looks at. */
    fun hasFailed(): Boolean = failed.value == true

    /**
     * When the section is set up, if it has no pick yet: shows the saved pick at once and asks the
     * server for a new one only when it is missing or old. A view created again with a pick on
     * screen asks nothing.
     */
    fun loadIfEmpty() {
        if (shown.value == null) load()
    }

    /** Shows the saved pick, and asks for a new one only when it is missing or old. */
    fun load() = loadSaved(force = false)

    /** Rebind the saved pick and request a fresh one for a changed folder. */
    fun loadForFolderSwitch() = loadSaved(force = true)

    private fun loadSaved(force: Boolean) {
        val mine = ++loadNumber
        val scope = folderScope.get()
        val serverId = store.get().serverIdForRequest()
        if (serverId == null) {
            send(mine, null, scope)
            return
        }

        store.get().readAsync(serverId, SavedSongListStore.discoveryKey(scope)) { saved ->
            // A newer load began, the folder changed or the server did while the copy was read: it is not for the page now.
            if (mine != loadNumber || !stillActive(serverId)) return@readAsync

            if (saved == null) {
                send(mine, serverId, scope)
                return@readAsync
            }
            shown.value = saved.songs
            val age = clock() - saved.savedAt
            if (force || age < 0 || age >= maxAgeMillis) {
                send(mine, serverId, scope)
            } else {
                // A pick that is young enough is the last answer: with no songs it is "No content", not "Loading".
                failed.value = false
            }
        }
    }

    /** The pull to refresh: always asks for a new pick, whatever is saved. */
    fun refresh() {
        val mine = ++loadNumber
        send(mine, store.get().serverIdForRequest(), folderScope.get())
    }

    /**
     * The app is back online: asks again only when the last load failed, with no saved copy read
     * first (the pick on screen, if any, stays until the answer). A load that was answered is left alone.
     */
    fun reloadIfFailed() {
        if (failed.value != true) return
        failed.value = null
        refresh()
    }

    /** The music folder changed: the pick on screen and the outcome are of the old one. [load] shows the new folder's. */
    fun clear() {
        loadNumber++
        shown.value = null
        failed.value = null
    }

    /** False when the active server is no longer the one the load was started for. */
    private fun stillActive(serverId: String?): Boolean = serverId == null || store.get().serverIdForRequest() == serverId

    /**
     * The pull to refresh that tells its outcome: like [refresh], and [onResult] is called exactly
     * once with [RefreshResult.FAILED] or [RefreshResult.DONE] when the request ended. The caller
     * runs `ManualRefresh` first and calls this only when the app is online: the section's own
     * offline flag follows the state with a delay, so it is not consulted here, and a server that
     * just came back is asked at once. Offline, the caller reports [RefreshResult.OFFLINE] itself.
     */
    fun refresh(onResult: Consumer<RefreshResult>) {
        val mine = ++loadNumber
        send(mine, store.get().serverIdForRequest(), folderScope.get(), onResult)
    }

    private fun send(mine: Int, serverId: String?, scope: String, report: Consumer<RefreshResult>? = null) {
        if (report == null && isOffline.value == true) {
            failed.value = true
            return
        }
        val count = if (serverId == null) 0L else store.get().changeCount(serverId)
        var live: LiveData<List<Child>>? = null
        var early: Boolean? = null // the request ended before it returned
        val onOutcome = Consumer<Boolean> { isFailure ->
            val answered = live
            if (answered == null) {
                early = isFailure
            } else {
                ended(mine, serverId, count, scope, answered, isFailure)
                report?.accept(if (isFailure) RefreshResult.FAILED else RefreshResult.DONE)
            }
        }
        val started = request.apply(onOutcome)
        live = started
        early?.let {
            ended(mine, serverId, count, scope, started, it)
            report?.accept(if (it) RefreshResult.FAILED else RefreshResult.DONE)
        }
    }

    /**
     * The request of load [mine] ended. A failure keeps what is on screen. An answer replaces it
     * (a copy: the section's observers may filter the list in place) and is saved under the server
     * it was asked of, in the order it came.
     */
    private fun ended(mine: Int, serverId: String?, count: Long, scope: String, live: LiveData<List<Child>>, isFailure: Boolean) {
        store.get().deliverIfCurrent(serverId, count) {
            if (mine != loadNumber || !stillActive(serverId)) return@deliverIfCurrent
            if (!isFailure) {
                val answer = live.value.orEmpty()
                shown.value = ArrayList(answer)
                if (serverId != null) store.get().saveAsync(serverId, SavedSongListStore.discoveryKey(scope), ArrayList(answer), count)
            }
            failed.value = isFailure
        }
    }
}
