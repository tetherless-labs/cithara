package com.gesaracino.cithara.viewmodel

import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import com.gesaracino.cithara.library.songlist.SavedSongListStore
import com.gesaracino.cithara.repository.ListAnswer
import com.gesaracino.cithara.repository.ListOutcome
import com.gesaracino.cithara.repository.NoListReason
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
    // The number of the request sent last: only it says whether the section failed. A load that only reads the saved
    // pick takes a number too, and sends nothing while a pull runs.
    private var sentNumber = 0

    // The number of the pull's load that has not ended, 0 when there is none.
    // Pulls that have not ended; the request whose answer is shown, and the oldest one whose answer may still be.
    private var pulls = 0
    private var shownNumber = 0
    private var floor = 0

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
    fun loadForFolderSwitch() {
        floor = loadNumber + 1
        loadSaved(force = true)
    }



    private fun loadSaved(force: Boolean) {
        val mine = ++loadNumber
        val scope = folderScope.get()
        val serverId = store.get().serverIdForRequest()
        if (serverId == null) {
            send(mine, null, scope)
            return
        }

        store.get().readAsync(serverId, SavedSongListStore.discoveryKey(scope)) { saved ->
            // The folder or the server changed while the copy was read, or an answer is shown: it is not for the page now.
            if (mine < floor || mine < shownNumber || !stillActive(serverId)) return@readAsync

            // A newer read is out, or a pull asks: this load sends nothing of its own.
            val asks = mine == loadNumber && (force || pulls == 0)
            if (saved == null) {
                if (asks) send(mine, serverId, scope)
                return@readAsync
            }
            shown.value = saved.songs
            val age = clock() - saved.savedAt
            if (force || age < 0 || age >= maxAgeMillis) {
                if (asks) send(mine, serverId, scope)
            } else if (pulls == 0) {
                // A pick that is young enough is the last answer: with no songs it is "No content", not "Loading".
                failed.value = false
            }
        }
    }

    /** The server's library changed: a new pick, whatever is saved, and none asked for before it is shown. */
    fun refresh() {
        floor = loadNumber + 1
        askAgain()
    }

    private fun askAgain() {
        val mine = ++loadNumber
        send(mine, store.get().serverIdForRequest(), folderScope.get())
    }

    /**
     * The app is back online: asks again only when the last load failed, with no saved copy read
     * first (the pick on screen, if any, stays until the answer). A load that was answered is left alone.
     * Nothing is asked while a pull's load runs: the pull's own answers can be what brought the app
     * back online, and a new load would take the place of the one the person is waiting for.
     */
    fun reloadIfFailed() {
        if (failed.value != true || pulls > 0) return
        failed.value = null
        askAgain()
    }

    /** The music folder changed: the pick on screen and the outcome are of the old one. [load] shows the new folder's. */
    fun clear() {
        floor = ++loadNumber + 1
        shown.value = null
        failed.value = null
    }

    /** False when the active server is no longer the one the load was started for. */
    private fun stillActive(serverId: String?): Boolean = serverId == null || store.get().serverIdForRequest() == serverId

    /**
     * The pull to refresh that tells how it ended: like [refresh], and [onEnded] is called exactly once when the request
     * ended. Called only with a device network: the section's own offline flag is not consulted, so a server marked
     * unreachable is asked too.
     */
    fun refresh(onEnded: Consumer<PullEnd>) {
        val mine = ++loadNumber
        pulls++
        send(mine, store.get().serverIdForRequest(), folderScope.get()) { end ->
            pulls--
            onEnded.accept(end)
        }
    }

    private fun send(mine: Int, serverId: String?, scope: String, report: Consumer<PullEnd>? = null) {
        if (report == null && isOffline.value == true) {
            failed.value = true
            return
        }
        sentNumber = mine
        val count = if (serverId == null) 0L else store.get().changeCount(serverId)
        var live: LiveData<List<Child>>? = null
        var early: ListAnswer? = null // the request ended before it returned
        var why: NoListReason? = null
        val finish = { answer: ListAnswer, answered: LiveData<List<Child>> ->
            ended(mine, serverId, count, scope, answered, answer != ListAnswer.LIST)
            report?.accept(pullEndOf(answer, why))
        }
        val onOutcome = ListOutcome({ why = it }) { answer ->
            val answered = live
            if (answered == null) early = answer else finish(answer, answered)
        }
        val started = request.apply(onOutcome)
        live = started
        early?.let { finish(it, started) }
    }

    /**
     * The request of load [mine] ended. A failure keeps what is on screen. An answer replaces it
     * (a copy: the section's observers may filter the list in place) and is saved under the server
     * it was asked of, in the order it came.
     */
    private fun ended(mine: Int, serverId: String?, count: Long, scope: String, live: LiveData<List<Child>>, isFailure: Boolean) {
        store.get().deliverIfCurrent(serverId, count) {
            if (mine < floor || mine < shownNumber || !stillActive(serverId)) return@deliverIfCurrent
            if (!isFailure) {
                shownNumber = mine
                val answer = live.value.orEmpty()
                shown.value = ArrayList(answer)
                if (serverId != null) store.get().saveAsync(serverId, SavedSongListStore.discoveryKey(scope), ArrayList(answer), count)
            }
            // Only the request sent last says whether the load failed.
            if (mine == sentNumber) failed.value = isFailure
        }
    }
}
