package com.gesaracino.cithara.ui.adapter

import android.os.Bundle
import android.view.ContextThemeWrapper
import android.view.View
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ApplicationProvider
import com.gesaracino.cithara.R
import com.gesaracino.cithara.interfaces.ClickCallback
import com.gesaracino.cithara.library.shares.PendingShareEdit
import com.gesaracino.cithara.library.shares.ShareValue
import com.gesaracino.cithara.util.Constants
import java.util.Date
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

    /** The card and the dialog show a waiting edit; the edit saved over it has to know what the server's list says. */
    @Test fun theBundleOfTheShareMenuCarriesTheListedValueNextToTheShownOne() {
        var bundle: Bundle? = null
        val click = object : ClickCallback {
            override fun onShareLongClick(opened: Bundle) { bundle = opened }
        }
        val context = ContextThemeWrapper(ApplicationProvider.getApplicationContext<android.content.Context>(), R.style.AppTheme)
        val adapter = ShareHorizontalAdapter(click)
        adapter.setItems(listOf(Share(id = "s", description = "on the server", expires = Date(100))))
        adapter.setPending(emptyList())
        adapter.setPendingEdits(listOf(PendingShareEdit("s", "on the phone", 200, "pending")))
        val list = RecyclerView(context)
        list.layoutManager = LinearLayoutManager(context)
        list.adapter = adapter
        list.measure(View.MeasureSpec.makeMeasureSpec(1000, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(1000, View.MeasureSpec.EXACTLY))
        list.layout(0, 0, 1000, 1000)

        list.findViewHolderForAdapterPosition(0)!!.itemView.performLongClick()

        @Suppress("DEPRECATION")
        assertEquals("on the phone", bundle!!.getParcelable<Share>(Constants.SHARE_OBJECT)!!.description)
        @Suppress("DEPRECATION")
        assertEquals(ShareValue("on the server", 100), bundle!!.getParcelable<ShareValue>(Constants.SHARE_LISTED_VALUE))
    }
}
