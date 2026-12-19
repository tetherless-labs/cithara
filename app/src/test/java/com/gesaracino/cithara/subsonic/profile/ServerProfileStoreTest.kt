package com.gesaracino.cithara.subsonic.profile

import android.content.Context
import android.content.SharedPreferences
import androidx.lifecycle.LiveData
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.database.dao.ServerDao
import com.gesaracino.cithara.library.fakes.FakeServerDao
import com.gesaracino.cithara.model.Server
import com.gesaracino.cithara.repository.ServerRepository
import com.gesaracino.cithara.testutil.subsonic.SpecRequirement
import com.gesaracino.cithara.util.SettingsBackup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import kotlin.concurrent.thread

/**
 * ARCH-002 (OS-EXT-002, F-08). The profile of each server id is kept apart, rebuildable, never
 * throws on bad data, goes away with its server and is never part of a settings export. Runs on the
 * JVM with Robolectric so the store works over real SharedPreferences.
 */
@RunWith(AndroidJUnit4::class)
class ServerProfileStoreTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()

    private lateinit var prefs: SharedPreferences
    private lateinit var store: ServerProfileStore

    @Before
    fun setUp() {
        prefs = context.getSharedPreferences(ServerProfileStore.FILE_NAME, Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
        store = ServerProfileStore(prefs)
    }

    private fun fullProfile(tag: String = "a") = ServerProfile(
        openSubsonic = true,
        type = "type-$tag",
        serverVersion = "1.2.$tag",
        apiVersion = "1.16.1",
        extensions = mapOf(
            "songLyrics" to listOf(1, 2),
            "transcodeOffset" to listOf(1),
            "formPost" to emptyList(),
        ),
        unsupportedOperations = mapOf(
            "getLyricsBySongId" to UnsupportedOperation(learntAt = 1_700_000_000_000L, serverVersion = "1.2.$tag"),
            "getTopSongs" to UnsupportedOperation(learntAt = 1_700_000_100_000L, serverVersion = null),
        ),
        refreshedAt = 1_700_000_200_000L,
    )

    // --- isolation, delete, unknown ---

    @SpecRequirement("OS-EXT-002")
    @Test
    fun twoServersNeverSeeEachOthersData() {
        val a = fullProfile("a")
        val b = ServerProfile(openSubsonic = false, type = "other", extensions = mapOf("formPost" to listOf(1)), refreshedAt = 5L)
        store.put("srv-a", a)
        store.put("srv-b", b)

        assertEquals(a, store.get("srv-a"))
        assertEquals(b, store.get("srv-b"))

        // Changing one leaves the other alone.
        store.update("srv-a") { it.copy(extensions = emptyMap()) }
        assertEquals(emptyMap<String, List<Int>>(), store.get("srv-a").extensions)
        assertEquals(b, store.get("srv-b"))

        store.remove("srv-b")
        assertEquals(ServerProfile.EMPTY, store.get("srv-b"))
        assertEquals("type-a", store.get("srv-a").type)
    }

    @SpecRequirement("OS-EXT-002")
    @Test
    fun aServerWithoutAProfileDoesNotInheritAnother() {
        store.put("srv-a", fullProfile("a"))
        assertEquals(ServerProfile.EMPTY, store.get("srv-b"))
        assertTrue(store.get("srv-b").extensions.isEmpty())
    }

    @Test
    fun removeDeletesTheProfileAndItsKey() {
        store.put("srv-a", fullProfile())
        assertTrue(prefs.contains("srv-a"))

        store.remove("srv-a")

        assertFalse(prefs.contains("srv-a"))
        assertEquals(ServerProfile.EMPTY, store.get("srv-a"))
    }

    @Test
    fun removeOfAnUnknownServerDoesNothing() {
        store.put("srv-a", fullProfile())
        store.remove("srv-unknown")
        assertEquals(fullProfile(), store.get("srv-a"))
    }

    @Test
    fun unknownServerGivesAnEmptyProfile() {
        val profile = store.get("never-saved")
        assertEquals(ServerProfile.EMPTY, profile)
        assertFalse(profile.openSubsonic)
        assertEquals(null, profile.type)
        assertTrue(profile.extensions.isEmpty())
        assertTrue(profile.unsupportedOperations.isEmpty())
        assertFalse(profile.isRefreshed)
    }

    // --- bad stored data ---

    @Test
    fun malformedJsonGivesAnEmptyProfile() {
        for (bad in listOf("{not json", "", "   ", "[]", "[1,2]", "\"text\"", "42", "null", "{\"extensions\":", "{\"refreshedAt\":\"soon\"}", "{\"extensions\":[1]}")) {
            prefs.edit().putString("srv-a", bad).commit()
            assertEquals("stored value <$bad>", ServerProfile.EMPTY, store.get("srv-a"))
        }
    }

    @Test
    fun aValueOfAnotherTypeGivesAnEmptyProfile() {
        prefs.edit().putInt("srv-a", 7).commit()
        assertEquals(ServerProfile.EMPTY, store.get("srv-a"))
    }

    @Test
    fun aBadProfileCanBeReplaced() {
        prefs.edit().putString("srv-a", "{broken").commit()
        store.put("srv-a", fullProfile())
        assertEquals(fullProfile(), store.get("srv-a"))
    }

    @Test
    fun jsonMissingFieldsGivesSafeDefaults() {
        prefs.edit().putString("srv-a", "{}").commit()
        assertEquals(ServerProfile.EMPTY, store.get("srv-a"))

        prefs.edit().putString("srv-a", """{"type":"navidrome","extensions":{"songLyrics":[1]}}""").commit()
        val partial = store.get("srv-a")
        assertEquals("navidrome", partial.type)
        assertEquals(mapOf("songLyrics" to listOf(1)), partial.extensions)
        assertFalse(partial.openSubsonic)
        assertEquals(null, partial.serverVersion)
        assertEquals(null, partial.apiVersion)
        assertTrue(partial.unsupportedOperations.isEmpty())
        assertEquals(0L, partial.refreshedAt)
    }

    @Test
    fun explicitNullsAndNullEntriesNeverReachNonNullProperties() {
        prefs.edit().putString(
            "srv-a",
            """
            {"openSubsonic":null,"type":null,"extensions":{"songLyrics":[1,null,2],"formPost":null,"":[1]},
             "unsupportedOperations":{"getTopSongs":null,"getLyrics":{},"getBookmarks":{"learntAt":5},"":{"learntAt":1}},
             "refreshedAt":null}
            """.trimIndent()
        ).commit()

        val profile = store.get("srv-a")

        assertFalse(profile.openSubsonic)
        assertEquals(mapOf("songLyrics" to listOf(1, 2), "formPost" to emptyList<Int>()), profile.extensions)
        // A record without its time cannot expire, so it is dropped: the operation is tried again.
        assertEquals(mapOf("getBookmarks" to UnsupportedOperation(5L, null)), profile.unsupportedOperations)
        assertEquals(0L, profile.refreshedAt)
    }

    @Test
    fun unknownFieldsAreIgnored() {
        prefs.edit().putString("srv-a", """{"openSubsonic":true,"somethingNew":{"x":1}}""").commit()
        assertEquals(ServerProfile(openSubsonic = true), store.get("srv-a"))
    }

    // --- round trip ---

    @Test
    fun aFullProfileSurvivesARoundTrip() {
        val profile = fullProfile()
        store.put("srv-a", profile)

        val read = store.get("srv-a")

        assertEquals(profile, read)
        assertEquals(listOf(1, 2), read.extensions["songLyrics"])
        assertEquals(UnsupportedOperation(1_700_000_000_000L, "1.2.a"), read.unsupportedOperations["getLyricsBySongId"])
        assertEquals(1_700_000_200_000L, read.refreshedAt)
        assertTrue(read.isRefreshed)
    }

    @Test
    fun aRoundTripSurvivesANewStoreOverTheSameFile() {
        store.put("srv-a", fullProfile())
        val again = ServerProfileStore(context.getSharedPreferences(ServerProfileStore.FILE_NAME, Context.MODE_PRIVATE))
        assertEquals(fullProfile(), again.get("srv-a"))
    }

    @Test
    fun putReplacesTheWholeProfile() {
        store.put("srv-a", fullProfile())
        val smaller = ServerProfile(openSubsonic = true, refreshedAt = 9L)
        store.put("srv-a", smaller)
        assertEquals(smaller, store.get("srv-a"))
    }

    @Test
    fun profilesLiveInTheirOwnFileAsJson() {
        store.put("srv-a", fullProfile())
        assertEquals("server_profiles", ServerProfileStore.FILE_NAME)
        val raw = context.getSharedPreferences("server_profiles", Context.MODE_PRIVATE).getString("srv-a", null)
        assertTrue(raw!!.startsWith("{") && raw.contains("songLyrics"))
        assertEquals(setOf("srv-a"), prefs.all.keys)
    }

    @Test
    fun updateChangesOneFieldAndKeepsTheRest() {
        store.put("srv-a", fullProfile())
        val result = store.update("srv-a") { it.copy(refreshedAt = 99L) }
        assertEquals(fullProfile().copy(refreshedAt = 99L), result)
        assertEquals(result, store.get("srv-a"))
    }

    @Test
    fun updateOfAnUnknownServerStartsFromAnEmptyProfile() {
        val result = store.update("srv-new") { it.copy(openSubsonic = true) }
        assertEquals(ServerProfile(openSubsonic = true), result)
        assertEquals(result, store.get("srv-new"))
    }

    @Test
    fun concurrentUpdatesLoseNothing() {
        val workers = 8
        val start = CountDownLatch(1)
        val threads = (0 until workers).map { n ->
            thread {
                start.await()
                repeat(10) { i ->
                    store.update("srv-a") {
                        it.copy(unsupportedOperations = it.unsupportedOperations + ("op-$n-$i" to UnsupportedOperation(1L)))
                    }
                }
            }
        }
        start.countDown()
        threads.forEach { it.join() }
        assertEquals(workers * 10, store.get("srv-a").unsupportedOperations.size)
    }

    // --- settings backup ---

    @Test
    fun aSettingsExportContainsNoProfileData() {
        val global = PreferenceManager.getDefaultSharedPreferences(context)
        global.edit().clear().putBoolean("wifi_only", true).commit()
        store.put("srv-secret-id", fullProfile("zz"))

        val keys = SettingsBackup.keys(context)
        val export = SettingsBackup.exportSettings(global, keys)

        for (leak in listOf("srv-secret-id", "songLyrics", "transcodeOffset", "getLyricsBySongId", "type-zz", "server_profiles", "1700000000000")) {
            assertFalse("export leaks <$leak>: $export", export.contains(leak))
        }
        assertTrue(export.contains("wifi_only"))
        // The profile file is not the default preferences file the export reads.
        assertFalse(global.contains("srv-secret-id"))
        assertNotEquals("${context.packageName}_preferences", ServerProfileStore.FILE_NAME)
        assertFalse(keys.containsKey("srv-secret-id"))
    }

    @Test
    fun evenAProfileInTheDefaultPreferencesIsNotExported() {
        // The export works from an explicit key map: a key that is not in it never leaves the device.
        val global = PreferenceManager.getDefaultSharedPreferences(context)
        global.edit().clear().commit()
        ServerProfileStore(global).put("srv-secret-id", fullProfile("zz"))

        val export = SettingsBackup.exportSettings(global, SettingsBackup.keys(context))

        assertFalse(export.contains("srv-secret-id"))
        assertFalse(export.contains("songLyrics"))
    }

    // --- deleting a server through ServerRepository ---

    private class RecordingServerDao : ServerDao {
        val deleted = mutableListOf<String>()

        override fun delete(server: Server) { deleted += server.serverId }
        override fun getAll(): LiveData<List<Server>> = throw UnsupportedOperationException()
        override fun insert(server: Server) = throw UnsupportedOperationException()
        override fun insertNew(server: Server) = throw UnsupportedOperationException()
        override fun getById(id: String): Server? = throw UnsupportedOperationException()
        override fun getAllSync(): List<Server> = throw UnsupportedOperationException()
        override fun update(server: Server) = throw UnsupportedOperationException()
        override fun enablePasswordMethod(id: String) = throw UnsupportedOperationException()
    }

    @Test
    fun deletingAServerRemovesItsProfileAndOnlyItsProfile() {
        store.put("srv-a", fullProfile("a"))
        store.put("srv-b", fullProfile("b"))
        val dao = RecordingServerDao()
        val purged = mutableListOf<String>()

        ServerRepository.DeleteThreadSafe(dao, FakeServerDao.server("srv-a"), { store }, { purged += it }).run()

        assertEquals(listOf("srv-a"), dao.deleted)
        assertEquals(listOf("srv-a"), purged)
        assertEquals(ServerProfile.EMPTY, store.get("srv-a"))
        assertFalse(prefs.contains("srv-a"))
        assertEquals(fullProfile("b"), store.get("srv-b"))
    }

    @Test
    fun deletingAServerWithoutAProfileIsHarmless() {
        store.put("srv-b", fullProfile("b"))
        val dao = RecordingServerDao()

        ServerRepository.DeleteThreadSafe(dao, FakeServerDao.server("srv-a"), { store }, { }).run()

        assertEquals(listOf("srv-a"), dao.deleted)
        assertEquals(fullProfile("b"), store.get("srv-b"))
    }
}
