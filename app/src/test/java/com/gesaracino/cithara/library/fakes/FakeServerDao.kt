package com.gesaracino.cithara.library.fakes

import androidx.lifecycle.LiveData
import com.gesaracino.cithara.database.dao.ServerDao
import com.gesaracino.cithara.model.Server

/** Minimal [ServerDao]: only [getById] and [getAllSync] work, over a mutable set of server ids. Everything else throws. */
class FakeServerDao(vararg serverIds: String) : ServerDao {
    private val ids = serverIds.toMutableSet()

    /** Number of [getById] calls. */
    var getByIdCalls = 0
        private set

    fun add(id: String) { ids += id }
    fun remove(id: String) { ids -= id }

    override fun getById(id: String): Server? {
        getByIdCalls++
        return if (id in ids) server(id) else null
    }

    override fun getAll(): LiveData<List<Server>> = unsupported()
    override fun insert(server: Server) = unsupported()
    override fun insertNew(server: Server) = unsupported()
    override fun getAllSync(): List<Server> = ids.map { server(it) }
    override fun update(server: Server) = unsupported()
    override fun enablePasswordMethod(id: String) = unsupported()
    override fun delete(server: Server) = unsupported()

    private fun unsupported(): Nothing = throw UnsupportedOperationException("not used by the synchronizer")

    companion object {
        fun server(id: String) = Server(
            serverId = id,
            serverName = "Server $id",
            username = "test-user",
            password = "test-pass",
            address = "https://music.test.invalid",            timestamp = 1L,
            isLowSecurity = false,
            clientCert = null,
        )
    }
}
