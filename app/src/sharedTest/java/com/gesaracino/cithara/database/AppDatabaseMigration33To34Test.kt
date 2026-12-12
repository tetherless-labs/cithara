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
class AppDatabaseMigration33To34Test {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    @get:Rule val helper = TestDatabases.migrationHelper(InstrumentationRegistry.getInstrumentation())
    @After fun cleanup() { context.deleteDatabase("migration33-34") }

    @Test fun outboxStartsEmptyAndExistingWorkSurvives() {
        helper.createDatabase("migration33-34", 33).apply {
            execSQL("INSERT INTO pending_play (server_id, song_id, played_at) VALUES ('s1', 'song', 123)")
            close()
        }
        helper.runMigrationsAndValidate("migration33-34", 34, true, *TestDatabases.manualMigrations).use { db ->
            db.query("SELECT count(*) FROM outbox_entry").use { it.moveToFirst(); assertEquals(0, it.getInt(0)) }
            db.query("SELECT count(*) FROM pending_play").use { it.moveToFirst(); assertEquals(1, it.getInt(0)) }
        }
    }
}
