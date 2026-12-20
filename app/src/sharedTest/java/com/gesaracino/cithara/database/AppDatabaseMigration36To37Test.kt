package com.gesaracino.cithara.database

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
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
 * 36 to 37 adds the nullable `favorite.refusal_code` (a like the server definitively refused): the queued
 * likes keep every value and stay sendable (`refusal_code` null), the other outbox rows are untouched, and a fresh
 * database at 37 stores a refusal.
 */
@RunWith(AndroidJUnit4::class)
@OptIn(markerClass = [UnstableApi::class])
class AppDatabaseMigration36To37Test {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    @get:Rule val helper = TestDatabases.migrationHelper(InstrumentationRegistry.getInstrumentation())
    @After fun cleanup() {
        context.deleteDatabase("migration36-37")
        context.deleteDatabase("fresh37")
    }

    @Test fun queuedLikesAndPendingOperationsSurviveAndGetANullRefusal() {
        helper.createDatabase("migration36-37", 36).apply {
            execSQL("INSERT INTO favorite (timestamp, songId, albumId, artistId, toStar, server_id) VALUES (10, 'song-1', NULL, NULL, 1, 'srv-a')")
            execSQL("INSERT INTO favorite (timestamp, songId, albumId, artistId, toStar, server_id) VALUES (11, NULL, 'album-1', NULL, 0, 'srv-a')")
            execSQL("INSERT INTO favorite (timestamp, songId, albumId, artistId, toStar, server_id) VALUES (12, NULL, NULL, 'artist-1', 1, 'srv-b')")
            // A like from before v27 has no server: it stays unresolved.
            execSQL("INSERT INTO favorite (timestamp, songId, albumId, artistId, toStar, server_id) VALUES (13, 'legacy', NULL, NULL, 1, NULL)")
            // Pending operations of the other outbox tables are not touched by the migration.
            execSQL(
                "INSERT INTO outbox_entry (server_id, operation_id, revision, kind, ordering_key, payload, created_at, next_attempt_at, attempts, state) " +
                    "VALUES ('srv-a', 'op-1', 'rev-1', 'rating', 'song:song-1', '{\"x\":1}', 5, 6, 2, 'retry')",
            )
            execSQL("INSERT INTO pending_play (server_id, song_id, played_at, attempts, next_attempt_at) VALUES ('srv-a', 'song-1', 99, 1, 3)")
            close()
        }

        helper.runMigrationsAndValidate("migration36-37", 37, true, *TestDatabases.manualMigrations).use { db ->
            db.query("SELECT timestamp, songId, albumId, artistId, toStar, server_id, refusal_code FROM favorite ORDER BY timestamp").use {
                assertEquals(4, it.count)
                it.moveToFirst()
                assertEquals(10L, it.getLong(0)); assertEquals("song-1", it.getString(1)); assertNull(it.getString(2)); assertNull(it.getString(3))
                assertEquals(1, it.getInt(4)); assertEquals("srv-a", it.getString(5)); assertTrue(it.isNull(6))
                it.moveToNext()
                assertEquals(11L, it.getLong(0)); assertEquals("album-1", it.getString(2)); assertEquals(0, it.getInt(4)); assertTrue(it.isNull(6))
                it.moveToNext()
                assertEquals(12L, it.getLong(0)); assertEquals("artist-1", it.getString(3)); assertEquals("srv-b", it.getString(5)); assertTrue(it.isNull(6))
                it.moveToNext()
                assertEquals(13L, it.getLong(0)); assertEquals("legacy", it.getString(1)); assertTrue(it.isNull(5)); assertTrue(it.isNull(6))
                assertFalse(it.moveToNext())
            }
            db.query("SELECT operation_id, revision, kind, ordering_key, payload, created_at, next_attempt_at, attempts, state FROM outbox_entry").use {
                assertEquals(1, it.count); it.moveToFirst()
                assertEquals("op-1", it.getString(0)); assertEquals("rev-1", it.getString(1)); assertEquals("rating", it.getString(2))
                assertEquals("song:song-1", it.getString(3)); assertEquals("{\"x\":1}", it.getString(4))
                assertEquals(5L, it.getLong(5)); assertEquals(6L, it.getLong(6)); assertEquals(2, it.getInt(7)); assertEquals("retry", it.getString(8))
            }
            db.query("SELECT song_id, played_at, attempts, next_attempt_at FROM pending_play").use {
                assertEquals(1, it.count); it.moveToFirst()
                assertEquals("song-1", it.getString(0)); assertEquals(99L, it.getLong(1)); assertEquals(1, it.getInt(2)); assertEquals(3L, it.getLong(3))
            }
        }
    }

    @Test fun theMigratedDatabaseOpensThroughRoomAndAcceptsARefusal() {
        helper.createDatabase("migration36-37", 36).apply {
            execSQL("INSERT INTO favorite (timestamp, songId, albumId, artistId, toStar, server_id) VALUES (10, 'song-1', NULL, NULL, 1, 'srv-a')")
            close()
        }
        helper.runMigrationsAndValidate("migration36-37", 37, true, *TestDatabases.manualMigrations).close()

        val db = androidx.room.Room.databaseBuilder(context, com.gesaracino.cithara.database.AppDatabase::class.java, "migration36-37")
            .addAutoMigrationSpec(TestDatabases.noActiveServerSpec())
            .addMigrations(*TestDatabases.manualMigrations)
            .allowMainThreadQueries()
            .build()
        try {
            val row = db.favoriteDao().getForServer("srv-a").single()
            assertEquals(Favorite(10, "song-1", null, null, true, "srv-a", null), row)
            assertEquals(1, db.favoriteDao().markRefused("srv-a", 10, "SUBSONIC_50"))
            assertEquals("SUBSONIC_50", db.favoriteDao().getForServer("srv-a").single().refusalCode)
        } finally { db.close() }
    }

    @Test fun aFreshInstallCreatesVersion37WithTheNullableColumn() {
        helper.createDatabase("fresh37", 37).apply {
            execSQL("INSERT INTO favorite (timestamp, songId, albumId, artistId, toStar, server_id) VALUES (1, 'song-1', NULL, NULL, 1, 'srv-a')")
            execSQL("INSERT INTO favorite (timestamp, songId, albumId, artistId, toStar, server_id, refusal_code) VALUES (2, 'song-2', NULL, NULL, 1, 'srv-a', 'SUBSONIC_50')")
            query("SELECT timestamp, refusal_code FROM favorite ORDER BY timestamp").use {
                it.moveToFirst(); assertTrue(it.isNull(1)); it.moveToNext(); assertEquals("SUBSONIC_50", it.getString(1))
            }
            query("PRAGMA table_info(favorite)").use {
                var found = false
                while (it.moveToNext()) if (it.getString(1) == "refusal_code") { found = true; assertEquals(0, it.getInt(3)) }
                assertTrue("refusal_code must exist and be nullable", found)
            }
            close()
        }
        val db = TestDatabases.inMemory(context)
        try { assertEquals(37, db.openHelper.readableDatabase.version) } finally { db.close() }
    }
}
