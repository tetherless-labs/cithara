package com.gesaracino.cithara.library.outbox

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.gesaracino.cithara.database.TestDatabases
import com.gesaracino.cithara.library.sync.ServerChangeCounter
import com.gesaracino.cithara.model.Server
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
@OptIn(markerClass = [UnstableApi::class])
class OutboxStoreTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val name = "outbox-store-test"
    @After fun cleanup() { context.deleteDatabase(name) }
    private fun server(id: String) = Server(id, id, "user", "secret", "https://example.test", 0, false, null)

    @Test fun transactionRevisionRestartAndIdentityIsolation() = runBlocking {
        val db = TestDatabases.buildProduction(context, name)
        db.serverDao().insertNew(server("a")); db.serverDao().insertNew(server("b"))
        val changes = ServerChangeCounter()
        val store = OutboxStore(db, changes)
        val epoch = changes.current("a")
        assertTrue(store.enqueue("a", epoch, "op", "rating", "item", "v1", 1) {})
        val old = db.outboxDao().get("a", "op")!!
        assertTrue(store.enqueue("a", epoch, "op", "rating", "item", "v2", 2) {})
        assertEquals(0, db.outboxDao().acknowledge("a", "op", old.revision))
        assertEquals(0, db.outboxDao().updateDelivery("a", "op", old.revision, "retry", 1, 10))
        assertTrue(store.enqueue("b", changes.current("b"), "op", "rating", "item", "b", 1) {})
        try {
            store.enqueue("a", epoch, "failed", "rating", "item", "x", 1) {
                db.serverDao().update(server("a").copy(serverName = "projection"))
                error("rollback")
            }
            fail("projection failure must abort")
        } catch (_: IllegalStateException) { }
        assertNull(db.outboxDao().get("a", "failed"))
        assertEquals("a", db.serverDao().getById("a").serverName)
        db.close()

        val reopened = TestDatabases.buildProduction(context, name)
        assertEquals("v2", reopened.outboxDao().get("a", "op")!!.payload)
        // Cosmetic changes retain work; a different account invalidates it atomically.
        assertFalse(reopened.serverMutationDao().updateAndInvalidate(server("a").copy(serverName = "renamed")))
        assertNotNull(reopened.outboxDao().get("a", "op"))
        assertFalse(reopened.serverMutationDao().updateAndInvalidate(server("a").copy(address = "HTTPS://EXAMPLE.TEST/")))
        assertNotNull(reopened.outboxDao().get("a", "op"))
        val fence = ServerChangeCounter()
        val reopenedStore = OutboxStore(reopened, fence)
        val oldEpoch = fence.current("a")
        val savedBeforeReplacement = reopened.outboxDao().get("a", "op")!!
        fence.beginPurge("a")
        assertTrue(reopened.serverMutationDao().updateAndInvalidate(server("a").copy(username = "other")))
        fence.endPurge("a")
        // A late legacy-sign-in result changes only the flag, never restoring the old identity.
        reopened.serverDao().enablePasswordMethod("a")
        assertEquals("other", reopened.serverDao().getById("a").username)
        assertTrue(reopened.serverDao().getById("a").isLowSecurity)
        assertFalse(reopenedStore.enqueue("a", oldEpoch, "late", "rating", "item", "x", 3) {})
        assertFalse(reopenedStore.deliverIfCurrent(savedBeforeReplacement, oldEpoch) { fail("stale delivery") })
        reopened.close() // Simulate process death before asynchronous cache purge.
        val afterCrash = TestDatabases.buildProduction(context, name)
        assertNull(afterCrash.outboxDao().get("a", "op"))
        assertNotNull(afterCrash.outboxDao().get("b", "op"))
        afterCrash.serverMutationDao().deleteAndInvalidate(server("b"))
        assertNull(afterCrash.outboxDao().get("b", "op"))
        afterCrash.close()
    }
}
