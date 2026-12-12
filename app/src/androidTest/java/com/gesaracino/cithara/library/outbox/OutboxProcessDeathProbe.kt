package com.gesaracino.cithara.library.outbox

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.gesaracino.cithara.database.TestDatabases
import com.gesaracino.cithara.library.rating.RatingItemType
import com.gesaracino.cithara.library.rating.RatingOutbox
import com.gesaracino.cithara.library.sync.ServerChangeCounter
import com.gesaracino.cithara.model.Server
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.Assume.assumeTrue
import org.junit.runner.RunWith

/** Run seed and verify separately, with `am kill` between them; the database is synthetic. */
@RunWith(AndroidJUnit4::class)
@OptIn(markerClass = [UnstableApi::class])
class OutboxProcessDeathProbe {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val name = "outbox-process-death-probe"

    @Test fun seed() = runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("processDeathProbe") == "true")
        context.deleteDatabase(name)
        val db = TestDatabases.buildProduction(context, name)
        try {
            db.serverDao().insertNew(Server("synthetic", "synthetic", "user", "secret", "https://example.test", 0, false, null))
            val changes = ServerChangeCounter()
            val outbox = RatingOutbox(db, OutboxStore(db, changes), changes,
                { _, revision, _, _ -> WriteResult.Confirmed(revision) }, { false })
            assertTrue(outbox.enqueue("synthetic", 0, RatingItemType.ARTIST, "synthetic-item", 4, 1))
        } finally { db.close() }
    }

    @Test fun verify() = runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("processDeathProbe") == "true")
        val db = TestDatabases.buildProduction(context, name)
        try {
            val row = db.outboxDao().get("synthetic", "rating:ARTIST:synthetic-item")
            assertEquals("pending", row?.state)
            assertEquals(RatingOutbox.KIND, row?.kind)
        } finally { db.close(); context.deleteDatabase(name) }
    }
}
