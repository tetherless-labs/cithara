package com.gesaracino.cithara.database

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** 35 to 36 drops `server.local_address`: the server keeps every other column. */
@RunWith(AndroidJUnit4::class)
@OptIn(markerClass = [UnstableApi::class])
class AppDatabaseMigration35To36Test {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    @get:Rule val helper = TestDatabases.migrationHelper(InstrumentationRegistry.getInstrumentation())
    @After fun cleanup() { context.deleteDatabase("migration35-36") }

    @Test fun aServerKeepsEverythingButItsLocalAddress() {
        helper.createDatabase("migration35-36", 35).apply {
            execSQL(
                "INSERT INTO server (id, server_name, username, password, address, local_address, timestamp, low_security, client_cert, custom_headers) " +
                    "VALUES ('srv-1', 'Home', 'alice', 'secret', 'https://music.example.org', 'http://192.168.1.5:4533', 1700000000000, 1, 'my-cert', 'X-Test: 1')"
            )
            execSQL(
                "INSERT INTO server (id, server_name, username, password, address, local_address, timestamp, low_security, client_cert, custom_headers) " +
                    "VALUES ('srv-2', 'Work', 'bob', 'pw', 'https://work.example.org', NULL, 5, 0, NULL, NULL)"
            )
            close()
        }

        helper.runMigrationsAndValidate("migration35-36", 36, true, *TestDatabases.manualMigrations).use { db ->
            db.query("SELECT * FROM server").use { assertEquals(-1, it.getColumnIndex("local_address")) }
            db.query(
                "SELECT id, server_name, username, password, address, timestamp, low_security, client_cert, custom_headers " +
                    "FROM server ORDER BY id"
            ).use {
                assertEquals(2, it.count)
                it.moveToFirst()
                assertEquals("srv-1", it.getString(0))
                assertEquals("Home", it.getString(1))
                assertEquals("alice", it.getString(2))
                assertEquals("secret", it.getString(3))
                assertEquals("https://music.example.org", it.getString(4))
                assertEquals(1700000000000L, it.getLong(5))
                assertEquals(1, it.getInt(6))
                assertEquals("my-cert", it.getString(7))
                assertEquals("X-Test: 1", it.getString(8))
                it.moveToNext()
                assertEquals("srv-2", it.getString(0))
                assertEquals(0, it.getInt(6))
                assertNull(it.getString(7))
                assertNull(it.getString(8))
                assertFalse(it.moveToNext())
            }
        }
    }
}
