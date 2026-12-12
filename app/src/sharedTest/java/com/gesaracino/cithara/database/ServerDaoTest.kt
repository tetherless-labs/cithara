package com.gesaracino.cithara.database

import android.content.Context
import android.database.sqlite.SQLiteConstraintException
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.gesaracino.cithara.database.dao.ServerDao
import com.gesaracino.cithara.model.Server
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Server identity hardening (P2-T1): `insertNew` must never overwrite an existing row, and
 * `getById` and `getAllSync` must read back what was stored.
 *
 * Uses an in-memory [AppDatabase] and fake values only.
 */
@RunWith(AndroidJUnit4::class)
@OptIn(markerClass = [UnstableApi::class])
class ServerDaoTest {

    private lateinit var db: AppDatabase
    private lateinit var dao: ServerDao

    @Before
    fun setUp() {
        val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
        db = TestDatabases.inMemory(context)
        dao = db.serverDao()
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun insertNewWithExistingIdThrowsAndKeepsOriginalRow() {
        val original = server(id = "srv-1", name = "Original")
        dao.insertNew(original)

        val duplicate = server(
            id = "srv-1",
            name = "Intruder",
            username = "other-user",
            password = "other-pass",
            address = "https://other.test.invalid",
            timestamp = 1800000000000,
            lowSecurity = false,
            clientCert = null,
            customHeaders = null,
        )
        try {
            dao.insertNew(duplicate)
            fail("insertNew must throw SQLiteConstraintException for an existing id")
        } catch (expected: SQLiteConstraintException) {
            // expected
        }

        val stored = dao.getById("srv-1")
        assertEquals(original, stored)
        assertEquals("Original", stored?.serverName)
        assertEquals("test-user", stored?.username)
        assertEquals("test-pass", stored?.password)
        assertEquals("https://music.test.invalid", stored?.address)
        assertEquals(1700000000000, stored?.timestamp)
        assertEquals(true, stored?.isLowSecurity)
        assertEquals("test-cert", stored?.clientCert)
        assertEquals("X-Test: 1", stored?.customHeaders)
        assertEquals(1, dao.getAllSync().size)
    }

    @Test
    fun getByIdReturnsTheRowOrNull() {
        val server = server(id = "srv-1", name = "One")
        dao.insertNew(server)

        assertEquals(server, dao.getById("srv-1"))
        assertNull(dao.getById("unknown"))
    }

    @Test
    fun getAllSyncReturnsAllRows() {
        assertEquals(emptyList<Server>(), dao.getAllSync())

        val first = server(id = "srv-1", name = "One")
        val second = server(id = "srv-2", name = "Two")
        dao.insertNew(first)
        dao.insertNew(second)

        assertEquals(setOf(first, second), dao.getAllSync().toSet())
        assertEquals(2, dao.getAllSync().size)
    }

    private fun server(
        id: String,
        name: String,
        username: String = "test-user",
        password: String = "test-pass",
        address: String = "https://music.test.invalid",
        timestamp: Long = 1700000000000,
        lowSecurity: Boolean = true,
        clientCert: String? = "test-cert",
        customHeaders: String? = "X-Test: 1",
    ) = Server(
        serverId = id,
        serverName = name,
        username = username,
        password = password,
        address = address,
        timestamp = timestamp,
        isLowSecurity = lowSecurity,
        clientCert = clientCert,
        customHeaders = customHeaders,
    )
}
