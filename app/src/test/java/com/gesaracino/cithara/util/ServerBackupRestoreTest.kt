package com.gesaracino.cithara.util

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.database.AppDatabase
import com.gesaracino.cithara.database.TestDatabases
import com.gesaracino.cithara.model.Server
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Importing the servers of a backup into a real (in-memory) server table. All values are made up. */
@RunWith(AndroidJUnit4::class)
class ServerBackupRestoreTest {
    private lateinit var database: AppDatabase
    private val dao get() = database.serverDao()

    @Before
    fun setUp() {
        database = TestDatabases.inMemory(ApplicationProvider.getApplicationContext())
    }

    @After
    fun tearDown() {
        database.close()
    }

    private fun saved(id: String, user: String, address: String, password: String = "typed-password") =
        Server(id, "Saved $id", user, password, address, 1L, false, "", null)

    private fun backup(servers: String, version: String = "1", format: String = "cithara-settings") =
        """{"format":"$format","version":$version,"settings":{"wifi_only":true},"servers":$servers}"""

    private val file = backup(
        """[
            {"name":"Home","address":"https://music.example.org","localAddress":"http://192.168.1.5:4533",
             "username":"alice","legacySignIn":true,"customHeaders":"X-Trace: on"},
            {"name":"Work","address":"https://work.example.org","username":"bob"}
        ]"""
    )

    @Test
    fun aFileAddsItsServersWithNewIdsAndEmptyPasswords() {
        val result = ServerBackup.restore(file, dao)

        assertEquals(ServerBackup.Restored(added = 2, inFile = 2), result)
        val rows = dao.allSync.sortedBy { it.serverName }
        assertEquals(listOf("Home", "Work"), rows.map { it.serverName })
        assertTrue(rows.all { it.password.isEmpty() })
        assertTrue(rows.all { it.serverId.isNotEmpty() })
        assertEquals(2, rows.map { it.serverId }.toSet().size)
        val home = rows.first()
        assertEquals("alice", home.username)
        assertEquals("https://music.example.org", home.address)
        // The "localAddress" of an older backup is read past: the server is imported without it.
        assertEquals(Server(home.serverId, "Home", "alice", "", "https://music.example.org", home.timestamp, true, "", "X-Trace: on"), home)
        assertTrue(home.isLowSecurity)
        assertEquals("X-Trace: on", home.customHeaders)
        assertEquals("", home.clientCert)
    }

    @Test
    fun theIdsComeFromTheGeneratorAndNeverTouchASavedRow() {
        dao.insertNew(saved("n1", "zed", "https://zed.example.org"))

        // The new rows get the ids the generator hands out, and the saved row is left as it is.
        val ids = ArrayDeque(listOf("n2", "n3"))
        val result = ServerBackup.restore(file, dao, { ids.removeFirst() }, 7L)

        assertEquals(2, result.added)
        assertEquals(setOf("n1", "n2", "n3"), dao.allSync.map { it.serverId }.toSet())
        assertEquals("typed-password", dao.getById("n1").password)
        assertEquals(7L, dao.getById("n2").timestamp)
    }

    @Test
    fun aServerAlreadySavedIsNotAddedAgainAndIsNotChanged() {
        // The same address (written differently) and user, with a password and another name.
        dao.insertNew(saved("mine", "alice", "HTTPS://Music.Example.org/"))

        val result = ServerBackup.restore(file, dao)

        assertEquals(ServerBackup.Restored(added = 1, inFile = 2), result)
        assertEquals(2, dao.allSync.size)
        val mine = dao.getById("mine")
        assertEquals("Saved mine", mine.serverName)
        assertEquals("typed-password", mine.password)
        assertEquals("HTTPS://Music.Example.org/", mine.address)
        assertFalse(mine.isLowSecurity)
        assertEquals(null, mine.customHeaders)
    }

    @Test
    fun theSameUserOnAnotherServerOrAnotherUserOnTheSameServerIsAdded() {
        dao.insertNew(saved("a", "bob", "https://music.example.org"))
        dao.insertNew(saved("b", "alice", "https://other.example.org"))

        assertEquals(2, ServerBackup.restore(file, dao).added)
        assertEquals(4, dao.allSync.size)
    }

    @Test
    fun importingTheSameFileTwiceAddsNothingTheSecondTime() {
        assertEquals(2, ServerBackup.restore(file, dao).added)
        val second = ServerBackup.restore(file, dao)

        assertEquals(ServerBackup.Restored(added = 0, inFile = 2), second)
        assertEquals(2, dao.allSync.size)
    }

    @Test
    fun theActiveServerIsNotChanged() {
        // The server in use is a saved row and the preferences. An import touches neither.
        dao.insertNew(saved("active", "alice", "https://music.example.org"))
        val before = dao.getById("active")
        val prefs = androidx.preference.PreferenceManager.getDefaultSharedPreferences(ApplicationProvider.getApplicationContext())
        prefs.edit().putString("server_id", "active").putString("user", "alice").putString("password", "typed-password").commit()

        ServerBackup.restore(file, dao)

        assertEquals(before, dao.getById("active"))
        assertEquals("active", prefs.getString("server_id", null))
        assertEquals("alice", prefs.getString("user", null))
        assertEquals("typed-password", prefs.getString("password", null))
    }

    @Test
    fun aVersion1FileWithoutServersAndAPredecessorFileAddNone() {
        val v1 = """{"format":"cithara-settings","version":1,"settings":{"wifi_only":true}}"""
        val predecessor = backup("""[{"address":"https://music.example.org","username":"alice"}]""", format = "tempus-settings")

        assertEquals(ServerBackup.Restored(0, 0), ServerBackup.restore(v1, dao))
        assertEquals(ServerBackup.Restored(0, 0), ServerBackup.restore(predecessor, dao))
        assertTrue(dao.allSync.isEmpty())
    }

    @Test
    fun aFileThatIsNotUsableAddsNone() {
        assertEquals(0, ServerBackup.restore("not json", dao).added)
        assertEquals(0, ServerBackup.restore(backup("[]", version = "2"), dao).added)
        assertTrue(dao.allSync.isEmpty())
    }

    @Test
    fun aMalformedEntryIsSkippedAndTheRestAreAdded() {
        val json = backup(
            """[5, {"address":"x"}, {"address":"https://ok.example.org","username":"carol"}]"""
        )

        assertEquals(ServerBackup.Restored(added = 1, inFile = 1), ServerBackup.restore(json, dao))
        assertEquals(listOf("carol"), dao.allSync.map { it.username })
    }
}
