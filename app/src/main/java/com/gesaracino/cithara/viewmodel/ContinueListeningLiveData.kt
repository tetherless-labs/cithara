package com.gesaracino.cithara.viewmodel

import android.content.SharedPreferences
import androidx.lifecycle.LiveData
import androidx.lifecycle.MediatorLiveData
import androidx.lifecycle.asLiveData
import com.gesaracino.cithara.App
import com.gesaracino.cithara.library.LibraryGraph
import com.gesaracino.cithara.library.bookmark.BookmarkDeletionOutbox
import com.gesaracino.cithara.library.server.ActiveServer
import com.gesaracino.cithara.repository.QueueRepository
import com.gesaracino.cithara.util.Preferences
import java.util.function.Consumer

/** Local resume points and queued deletions, observed only while the Home row is visible. */
@JvmSuppressWildcards
@androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])
internal class ContinueListeningLiveData(
    private val preferences: SharedPreferences,
    servers: LiveData<String?>,
    private val currentServer: () -> String?,
    private val deletions: (String) -> LiveData<*>,
    private val load: (Consumer<List<Preferences.ResumePoint>>) -> Unit,
    changes: LiveData<*>,
    purgeStarts: LiveData<*>,
    purgeEnds: LiveData<*>,
) : MediatorLiveData<List<@JvmSuppressWildcards Preferences.ResumePoint>?>() {
    private var selected: String? = null
    private var deletionSource: LiveData<*>? = null
    private var revision = 0L
    private val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (Preferences.isResumeStatePreference(key)) reload()
    }

    init {
        addSource(servers) { selectServer() }
        addSource(changes) { invalidateAndReload() }
        addSource(purgeStarts) { invalidateAndReload() }
        addSource(purgeEnds) { invalidateAndReload() }
    }

    override fun onActive() {
        preferences.registerOnSharedPreferenceChangeListener(listener)
        super.onActive()
        selectServer()
    }

    override fun onInactive() {
        revision++
        preferences.unregisterOnSharedPreferenceChangeListener(listener)
        super.onInactive()
    }

    private fun selectServer() {
        val server = currentServer()
        if (selected != server || deletionSource == null && server != null) {
            revision++
            value = null
            deletionSource?.let { removeSource(it) }
            selected = server
            deletionSource = server?.let(deletions)?.also { source -> addSource(source) { reload() } }
        }
        reload()
    }

    private fun invalidateAndReload() {
        revision++
        value = null
        selectServer()
    }

    fun reload() {
        val server = currentServer()
        if (server != selected) {
            selectServer()
            return
        }
        val request = ++revision
        if (server == null) {
            value = emptyList()
            return
        }
        load(Consumer { points ->
            if (request == revision && currentServer() == server) value = points
        })
    }

    companion object {
        @JvmStatic fun create(): ContinueListeningLiveData {
            val changes = LibraryGraph.serverChangeCounter
            return ContinueListeningLiveData(
                App.getInstance().preferences,
                ActiveServer.serverIdLiveData(),
                ActiveServer::current,
                { server -> LibraryGraph.database.outboxDao().observeKind(server, BookmarkDeletionOutbox.KIND).asLiveData() },
                QueueRepository::loadContinueListening,
                changes.countsLiveData(),
                changes.purgeStarts.asLiveData(),
                changes.purgeCompletions.asLiveData(),
            )
        }
    }
}
