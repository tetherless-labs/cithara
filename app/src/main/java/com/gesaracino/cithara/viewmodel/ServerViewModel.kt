package com.gesaracino.cithara.viewmodel

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.LiveData
import com.gesaracino.cithara.model.Server
import com.gesaracino.cithara.repository.ServerRepository

class ServerViewModel(application: Application) : AndroidViewModel(application) {
    private val repository = ServerRepository()
    val allServers: LiveData<List<Server>> = repository.liveServer

    fun insertServer(server: Server) {
        repository.insert(server)
    }

    /** [redirectOrigin]: the origin a write was redirected to, when the edit was opened to fix it (it keeps the library). */
    fun updateServer(server: Server, redirectOrigin: String? = null) {
        repository.update(server, redirectOrigin)
    }

    fun deleteServer(server: Server) {
        repository.delete(server)
    }
}