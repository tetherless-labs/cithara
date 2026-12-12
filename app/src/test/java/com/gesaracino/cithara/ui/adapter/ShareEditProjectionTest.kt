package com.gesaracino.cithara.ui.adapter

import com.gesaracino.cithara.library.shares.PendingShareEdit
import com.gesaracino.cithara.library.shares.ShareRevocationBridge
import com.gesaracino.cithara.subsonic.models.Share
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test
import java.util.Date

class ShareEditProjectionTest {
    @Test fun pendingEditUsesCopyAndKeepsExistingExpiryWhenOmitted() {
        val saved = Share(id = "s", description = "old", expires = Date(100))
        val displayed = ShareRevocationBridge.project(saved, PendingShareEdit("s", "new", null, "pending"))
        assertEquals("new", displayed.description)
        assertEquals(100L, displayed.expires?.time)
        assertEquals("old", saved.description)
    }

    @Test fun refusalShowsSavedServerData() {
        val saved = Share(id = "s", description = "old", expires = Date(100))
        assertSame(saved, ShareRevocationBridge.project(saved, PendingShareEdit("s", "new", 200, "refused")))
    }
    @Test fun freshConfirmedProjectionClearsAStaleCachedExpiry() {
        val cached = Share(id = "s", description = "old", expires = Date(100))
        val displayed = ShareRevocationBridge.project(cached, PendingShareEdit("s", "fresh", null, "confirmed"))
        assertEquals("fresh", displayed.description)
        assertEquals(null, displayed.expires)
        assertEquals(100L, cached.expires?.time)
    }

}
