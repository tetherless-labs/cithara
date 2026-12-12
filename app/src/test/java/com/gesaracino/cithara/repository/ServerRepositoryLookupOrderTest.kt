package com.gesaracino.cithara.repository

import androidx.lifecycle.LiveData
import com.gesaracino.cithara.database.dao.ServerDao
import com.gesaracino.cithara.library.fakes.FakeServerDao
import com.gesaracino.cithara.model.Server
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/** F-004: a lookup submitted after a save always sees it, because both run on the same single thread. */
class ServerRepositoryLookupOrderTest {
    private class Dao : ServerDao {
        @Volatile var row: Server = FakeServerDao.server("s1")

        override fun getById(id: String): Server? = row
        override fun update(server: Server) { row = server }
        override fun getAll(): LiveData<List<Server>> = throw UnsupportedOperationException()
        override fun insert(server: Server) = throw UnsupportedOperationException()
        override fun insertNew(server: Server) = throw UnsupportedOperationException()
        override fun getAllSync(): List<Server> = throw UnsupportedOperationException()
        override fun enablePasswordMethod(id: String) = throw UnsupportedOperationException()
        override fun delete(server: Server) = throw UnsupportedOperationException()
    }

    @Test
    fun aLookupAfterASlowUpdateReturnsTheUpdatedPassword() {
        val dao = Dao()
        val updated = dao.row.copy(password = "new-pass")
        // A slow save, as a real one that waits on the library graph can be.
        ServerRepository.WRITES.execute {
            Thread.sleep(300)
            dao.update(updated)
        }
        val found = AtomicReference<Server?>()
        val done = CountDownLatch(1)
        ServerRepository.findById(dao, "s1") { found.set(it); done.countDown() }

        assertTrue("the lookup did not answer", done.await(10, TimeUnit.SECONDS))
        assertEquals("new-pass", found.get()!!.password)
    }
}
