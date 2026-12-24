package com.gesaracino.cithara.viewmodel

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.LiveData
import com.gesaracino.cithara.model.Server
import com.gesaracino.cithara.repository.ServerRepository
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine

class ServerViewModel(application: Application) : AndroidViewModel(application) {
    private val repository = ServerRepository()
    val allServers: LiveData<List<Server>> = repository.liveServer

    fun insertServer(server: Server) {
        repository.insert(server)
    }

    /** Every saved server, after the saves already asked for; null when they cannot be read. */
    suspend fun savedServers(): List<Server>? = suspendCancellableCoroutine { continuation ->
        repository.findAll { if (continuation.isActive) continuation.resume(it) }
    }

    /**
     * [redirectOrigin]: the origin a write was redirected to, when the edit was opened to fix it (it keeps the library).
     * The other two say what the person agreed to, see [ServerRepository.update].
     */
    fun updateServer(
        server: Server,
        redirectOrigin: String? = null,
        sameLibraryConfirmed: Boolean = false,
        plainHttpAllowed: Boolean = false,
    ) {
        repository.update(server, redirectOrigin, sameLibraryConfirmed, plainHttpAllowed)
    }

    fun deleteServer(server: Server) {
        repository.delete(server)
    }
}