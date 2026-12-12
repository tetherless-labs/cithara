package com.gesaracino.cithara.ui.adapter

import com.gesaracino.cithara.interfaces.ClickCallback
import com.gesaracino.cithara.library.shares.PendingRevocation
import com.gesaracino.cithara.subsonic.models.Share
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.runner.RunWith
import org.junit.Assert.assertEquals
import org.junit.Test
import org.mockito.Mockito.mock

@RunWith(AndroidJUnit4::class)
class ShareRevocationProjectionTest {
    @Test fun cachedRowsStayUnavailableUntilFencedStateArrivesAndConfirmedIdsStayHidden() {
        val adapter = ShareHorizontalAdapter(mock(ClickCallback::class.java))
        val old = Share(id = "revoked", url = "https://example.invalid/share")
        val unrelated = Share(id = "other")
        adapter.setItems(listOf(old, unrelated))
        assertEquals(0, adapter.itemCount)
        adapter.setPending(listOf(PendingRevocation("revoked", "pending")))
        assertEquals(0, adapter.itemCount)
        adapter.setPendingEdits(emptyList())
        assertEquals(2, adapter.itemCount)
        adapter.setPending(listOf(PendingRevocation("revoked", "confirmed")))
        assertEquals(1, adapter.itemCount)
        assertEquals("other", adapter.getItem(0).id)
        adapter.setPendingUnavailable()
        assertEquals(0, adapter.itemCount)
    }
}
