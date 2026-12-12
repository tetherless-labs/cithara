package com.gesaracino.cithara.database

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
@OptIn(markerClass = [UnstableApi::class])
class AppDatabaseMigration34To35Test {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    @get:Rule val helper = TestDatabases.migrationHelper(InstrumentationRegistry.getInstrumentation())
    @After fun cleanup() { context.deleteDatabase("migration34-35") }

    private fun outboxRow(kind: String, operation: String) =
        "INSERT INTO outbox_entry (server_id, operation_id, revision, kind, ordering_key, payload, created_at, next_attempt_at, attempts, state) " +
            "VALUES ('s1', '$operation', 'r', '$kind', '$operation', '{}', 1, 1, 0, 'pending')"

    @Test fun lyricsAndQueueRowsOf34SurviveUnderNoServer() {
        helper.createDatabase("migration34-35", 34).apply {
            execSQL("INSERT INTO lyrics_cache (song_id, artist, title, lyrics, structured_lyrics, updated_at) VALUES ('song1', 'Ar', 'Ti', 'la la', NULL, 5)")
            execSQL(
                "INSERT INTO queue (id, track_order, last_play, playing_changed, stream_id, is_dir, is_video, title) " +
                    "VALUES ('q-1', 0, 7, 0, NULL, 0, 0, 'Queued One')"
            )
            close()
        }
        helper.runMigrationsAndValidate("migration34-35", 35, true, *TestDatabases.manualMigrations).use { db ->
            db.query("SELECT server_id, song_id, lyrics FROM lyrics_cache").use {
                assertEquals(1, it.count); it.moveToFirst()
                assertEquals("", it.getString(0)); assertEquals("song1", it.getString(1)); assertEquals("la la", it.getString(2))
            }
            db.query("SELECT server_id, id, track_order, last_play FROM queue").use {
                assertEquals(1, it.count); it.moveToFirst()
                assertEquals("", it.getString(0)); assertEquals("q-1", it.getString(1)); assertEquals(0, it.getInt(2)); assertEquals(7L, it.getLong(3))
            }
        }
    }

    @Test fun downloadRowsOf34SurviveUnderNoServerAndTheKeyNowHoldsTheServer() {
        helper.createDatabase("migration34-35", 34).apply {
            execSQL("INSERT INTO download (id, download_state, is_dir, is_video, title, album, artist) VALUES ('dl-1', 1, 0, 0, 'Song One', 'Album', 'Artist')")
            close()
        }
        helper.runMigrationsAndValidate("migration34-35", 35, true, *TestDatabases.manualMigrations).use { db ->
            db.query("SELECT server_id, id, download_state, title FROM download").use {
                assertEquals(1, it.count); it.moveToFirst()
                assertEquals("", it.getString(0)); assertEquals("dl-1", it.getString(1)); assertEquals(1, it.getInt(2)); assertEquals("Song One", it.getString(3))
            }
            // The same song id on another server is a second row, not a replacement.
            db.execSQL("INSERT INTO download (server_id, id, download_state, is_dir, is_video, title) VALUES ('srv-2', 'dl-1', 1, 0, 0, 'Other')")
            db.query("SELECT count(*) FROM download WHERE id = 'dl-1'").use { it.moveToFirst(); assertEquals(2, it.getInt(0)) }
        }
    }

    @Test fun oldRatingRowsAreDeletedOtherWorkSurvivesAndTheRatingTableExists() {
        helper.createDatabase("migration34-35", 34).apply {
            execSQL(outboxRow("rating", "rating:SONG:a"))
            execSQL(outboxRow("rating-confirmed", "rating-confirmed:SONG:a"))
            execSQL(outboxRow("play-report", "play:1"))
            execSQL("INSERT INTO library_song (server_id, id, is_dir, is_video, user_rating, title, updated_at) VALUES ('s1', 'song1', 0, 0, 4, 'T', 1)")
            execSQL("INSERT INTO library_album (server_id, id, year, user_rating, name, updated_at) VALUES ('s1', 'alb1', 0, 3, 'A', 1)")
            close()
        }
        helper.runMigrationsAndValidate("migration34-35", 35, true, *TestDatabases.manualMigrations).use { db ->
            db.query("SELECT kind FROM outbox_entry").use {
                assertEquals(1, it.count)
                it.moveToFirst()
                assertEquals("play-report", it.getString(0))
            }
            db.query("SELECT count(*) FROM user_item_state").use { it.moveToFirst(); assertEquals(0, it.getInt(0)) }
            db.query("SELECT * FROM effective_rating").use { assertEquals(0, it.count) }
            db.query("SELECT title FROM library_song WHERE server_id = 's1' AND id = 'song1'").use {
                assertEquals(1, it.count); it.moveToFirst(); assertEquals("T", it.getString(0))
                assertEquals(-1, it.getColumnIndex("user_rating"))
            }
            db.query("SELECT name FROM library_album WHERE server_id = 's1' AND id = 'alb1'").use {
                assertEquals(1, it.count); it.moveToFirst(); assertEquals("A", it.getString(0))
            }
            db.query("SELECT * FROM library_album").use { assertEquals(-1, it.getColumnIndex("user_rating")) }
            db.query("SELECT * FROM library_song").use { assertEquals(-1, it.getColumnIndex("user_rating")) }
        }
    }
}
