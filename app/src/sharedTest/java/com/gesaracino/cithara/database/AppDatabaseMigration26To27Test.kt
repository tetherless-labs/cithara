package com.gesaracino.cithara.database

import android.content.Context
import androidx.annotation.OptIn
import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import androidx.media3.common.util.UnstableApi
import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.gesaracino.cithara.model.Favorite
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Migration 26 to 27 (P5-T2): the auto-migration only adds the nullable `favorite.server_id`.
 *
 * Each test creates the starting version from the exported schema, fills it with raw SQL, migrates
 * it with [MigrationTestHelper.runMigrationsAndValidate], then reopens the same file through
 * [AppDatabase] and reads the rows back. It never uses `AppDatabase.getInstance()`: that one opens
 * the production file.
 */
@RunWith(AndroidJUnit4::class)
@OptIn(markerClass = [UnstableApi::class])
class AppDatabaseMigration26To27Test {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    // MigrationTestHelper creates the file with the target context, so open it with the same one.
    private val context: Context = instrumentation.targetContext

    @get:Rule
    val helper = TestDatabases.migrationHelper(instrumentation)

    @get:Rule
    val instantTaskExecutorRule = InstantTaskExecutorRule()

    private var roomDb: AppDatabase? = null

    @After
    fun tearDown() {
        roomDb?.close()
        roomDb = null
        context.deleteDatabase(TEST_DB)
    }

    @Test
    fun migrationKeepsEveryFavoriteRowWithANullServerId() {
        val v26 = helper.createDatabase(TEST_DB, 26)
        SampleV24Data.insert(v26)
        insertExtraFavorites(v26)
        v26.close()

        // Validates the migrated schema against 27.json (the `true` also validates dropped tables).
        helper.runMigrationsAndValidate(TEST_DB, 27, true).close()

        // The production configuration: a missing migration would fail here instead of wiping data.
        val db = TestDatabases.buildProduction(context, TEST_DB)
        roomDb = db

        val favorites = db.favoriteDao().all.sortedBy { it.timestamp }
        assertEquals(listOf(1700000010000L, 1700000020000L, 1700000030000L), favorites.map { it.timestamp })
        assertEquals("song-9", favorites[0].songId)
        assertTrue(favorites[0].toStar)
        assertEquals("alb-9", favorites[1].albumId)
        assertFalse(favorites[1].toStar)
        assertEquals("art-9", favorites[2].artistId)
        assertTrue(favorites[2].toStar)
        favorites.forEach { assertNull("legacy rows have no server", it.serverId) }

        // Unknown-origin rows survive migration but cannot be sent for an arbitrary account.
        db.favoriteDao().insert(Favorite(1700000040000L, "song-new", null, null, true, "srv-1"))
        db.favoriteDao().insert(Favorite(1700000050000L, "song-other", null, null, true, "srv-2"))
        assertEquals(
            listOf(1700000040000L),
            db.favoriteDao().getForServer("srv-1").map { it.timestamp },
        )
        assertEquals(
            listOf(1700000050000L),
            db.favoriteDao().getForServer("srv-2").map { it.timestamp },
        )
        assertEquals("srv-1", db.favoriteDao().all.first { it.songId == "song-new" }.serverId)

        db.close()
        roomDb = null
    }

    @Test
    fun chainFrom24To27KeepsTheSampleRowsAndTheFavoritesWithoutAServer() {
        val v24 = helper.createDatabase(TEST_DB, 24)
        SampleV24Data.insert(v24)
        v24.close()

        helper.runMigrationsAndValidate(TEST_DB, 27, true).close()

        val db = TestDatabases.buildProduction(context, TEST_DB)
        roomDb = db

        val servers = db.serverDao().getAll().getOrAwaitValue()
        assertEquals(listOf(SampleV24Data.SERVER_ID), servers.map { it.serverId })
        assertEquals(listOf("dl-2", "dl-1"), db.downloadDao().getAllSync("").map { it.id })
        assertEquals(listOf("q-1", "q-2"), db.queueDao().getAllSimple("").map { it.id })
        assertEquals(listOf("pl-1", "pl-2"), db.playlistDao().getAllSync(PlaylistTestSupport.partitionAfterBuild()).sortedBy { it.id }.map { it.id })
        assertTrue(db.pinnedPlaylistDao().isPinned(PlaylistTestSupport.partitionAfterBuild(), "pl-1"))
        val played = db.chronologyDao().getLastPlayed(SampleV24Data.SERVER_ID, 10).getOrAwaitValue()
        assertEquals(listOf("ch-2", "ch-1"), played.map { it.id })

        val favorites = db.favoriteDao().all.sortedBy { it.timestamp }
        assertEquals(listOf("song-9", null), favorites.map { it.songId })
        assertEquals(listOf(null, "alb-9"), favorites.map { it.albumId })
        favorites.forEach { assertNull(it.serverId) }
        assertTrue(db.favoriteDao().getForServer("any-server").isEmpty())

        // The tables of earlier versions are still there.
        for (table in listOf("library_album", "library_song", "library_artist", "library_sync_state")) {
            assertEquals("table $table must be empty", 0, db.countRows(table))
        }

        db.close()
        roomDb = null
    }

    /** A third queued change, so ordering and the "all rows kept" check cover more than the sample. */
    private fun insertExtraFavorites(db: SupportSQLiteDatabase) {
        db.execSQL(
            "INSERT INTO favorite (timestamp, songId, albumId, artistId, toStar) VALUES (1700000030000, NULL, NULL, 'art-9', 1)"
        )
    }

    private companion object {
        const val TEST_DB = "room-migration-26-27-test.db"
    }
}
