package com.gesaracino.cithara.repository

import android.content.Context
import androidx.lifecycle.LiveData
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.database.dao.ServerDao
import com.gesaracino.cithara.library.fakes.FakeServerDao
import com.gesaracino.cithara.model.Server
import com.gesaracino.cithara.subsonic.profile.ServerProfileStore
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/** Deleting a server removes its downloads (the hook runs once, with its id); fake data only. */
@RunWith(AndroidJUnit4::class)
class ServerRepositoryDeleteDownloadsTest {
    private class Dao : ServerDao {
        val deleted = mutableListOf<String>()
        val events = mutableListOf<String>()

        override fun delete(server: Server) { deleted += server.serverId; events += "row" }
        override fun getAll(): LiveData<List<Server>> = throw UnsupportedOperationException()
        override fun insert(server: Server) = throw UnsupportedOperationException()
        override fun insertNew(server: Server) = throw UnsupportedOperationException()
        override fun getById(id: String): Server? = throw UnsupportedOperationException()
        override fun getAllSync(): List<Server> = throw UnsupportedOperationException()
        override fun update(server: Server) = throw UnsupportedOperationException()
        override fun enablePasswordMethod(id: String) = throw UnsupportedOperationException()
    }

    private fun store(): ServerProfileStore =
        ServerProfileStore(
            ApplicationProvider.getApplicationContext<Context>().getSharedPreferences("t7-profiles", Context.MODE_PRIVATE),
        )

    @Test
    fun deletingAServerPurgesItsDownloadsOnceAfterTheRow() {
        val dao = Dao()
        val purged = mutableListOf<String>()

        ServerRepository.DeleteThreadSafe(
            dao, FakeServerDao.server("srv-a"), { store() }, { }, { dao.events += "downloads"; purged += it },
        ).run()

        assertEquals(listOf("srv-a"), purged)
        assertEquals(listOf("row", "downloads"), dao.events)
    }

    @Test
    fun noPurgeWhenTheRowCouldNotBeDeleted() {
        val dao = object : ServerDao by Dao() {
            override fun delete(server: Server) = throw IllegalStateException("fails")
        }
        val purged = mutableListOf<String>()

        runCatching {
            ServerRepository.DeleteThreadSafe(dao, FakeServerDao.server("srv-a"), { store() }, { }, { purged += it }).run()
        }

        assertEquals(emptyList<String>(), purged)
    }
}
