package com.gesaracino.cithara.library.remote

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.database.dao.ServerDao
import com.gesaracino.cithara.model.Server
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith
import java.lang.reflect.Proxy

/** A library sync of a server always goes to the server's own address. */
@RunWith(AndroidJUnit4::class)
class SyncAddressTest {
    private fun dao(server: Server): ServerDao = Proxy.newProxyInstance(
        ServerDao::class.java.classLoader, arrayOf(ServerDao::class.java),
    ) { _, method, _ ->
        if (method.name == "getById") server else throw UnsupportedOperationException(method.name)
    } as ServerDao

    private fun server() = Server(
        serverId = "s1",
        serverName = "Server",
        username = "user",
        password = "secret",
        address = "https://music.example.org/navidrome",
        timestamp = 1L,
        isLowSecurity = false,
        clientCert = null,
    )

    @Test
    fun theSyncClientPointsAtTheServerAddress() = runBlocking {
        val server = server()
        val client = LibraryRemoteDataSourceFactory(dao(server)).clientForServer("s1")

        assertNotNull(client)
        assertEquals("https://music.example.org/navidrome/rest", client!!.url.trimEnd('/'))
    }
}
