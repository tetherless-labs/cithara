package com.gesaracino.cithara.ui.settings

import android.content.Context
import androidx.fragment.app.FragmentActivity
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric

/** The "Streaming cache storage" row of Settings > Streaming & data, with and without a card. */
@RunWith(AndroidJUnit4::class)
class StreamingCacheStorageRowTest {
    class Page : PreferenceFragmentCompat() {
        override fun onCreatePreferences(savedInstanceState: android.os.Bundle?, rootKey: String?) {
            setPreferencesFromResource(R.xml.global_preferences, rootKey)
        }
    }

    private val context: Context get() = ApplicationProvider.getApplicationContext()

    private fun row(): Preference {
        val activity = Robolectric.buildActivity(FragmentActivity::class.java).setup().get()
        val page = Page()
        page.arguments = android.os.Bundle().apply {
            putString(PreferenceFragmentCompat.ARG_PREFERENCE_ROOT, "page_streaming")
        }
        activity.supportFragmentManager.beginTransaction().add(page, null).commitNow()
        return page.findPreference<Preference>(StreamingCacheStorageRow.KEY)!!
    }

    private val internal get() = context.getString(R.string.download_storage_internal_dialog_negative_button)
    private val external get() = context.getString(R.string.download_storage_external_dialog_positive_button)
    private val noCardLine get() = context.getString(R.string.settings_streaming_cache_storage_no_card)

    @Test
    fun withoutACardTheRowIsVisibleAndSaysInternalAndWhyItCannotChange() {
        val row = row()
        row.isVisible = false // what the old check did on a phone without a card

        StreamingCacheStorageRow.refresh(row, stored = 0, hasCard = false)

        assertTrue(row.isVisible)
        assertEquals("$internal\n$noCardLine", row.summary.toString())
        assertTrue(row.summary.toString().startsWith("Internal"))
        assertTrue(row.summary.toString().contains("microSD"))
    }

    @Test
    fun aStoredExternalWithTheCardGoneShowsInternalToo() {
        val row = row()

        StreamingCacheStorageRow.refresh(row, stored = 1, hasCard = false)

        assertTrue(row.isVisible)
        assertEquals("$internal\n$noCardLine", row.summary.toString())
    }

    @Test
    fun withACardTheSummaryFollowsTheStoredValue() {
        val row = row()

        StreamingCacheStorageRow.refresh(row, stored = 0, hasCard = true)
        assertEquals(internal, row.summary.toString())
        StreamingCacheStorageRow.refresh(row, stored = 1, hasCard = true)
        assertEquals(external, row.summary.toString())
        assertTrue(row.isVisible)
    }

    @Test
    fun withoutACardATapExplainsAndDoesNotOpenTheDialog() {
        val row = row()
        var dialogs = 0
        var explained = 0
        StreamingCacheStorageRow.bind(row, { false }, { dialogs++ }, { explained++ })

        assertTrue(row.onPreferenceClickListener!!.onPreferenceClick(row))

        assertEquals(0, dialogs)
        assertEquals(1, explained)
    }

    @Test
    fun withACardATapOpensTheDialog() {
        val row = row()
        var dialogs = 0
        var explained = 0
        StreamingCacheStorageRow.bind(row, { true }, { dialogs++ }, { explained++ })

        assertNotNull(row.onPreferenceClickListener)
        row.onPreferenceClickListener!!.onPreferenceClick(row)

        assertEquals(1, dialogs)
        assertEquals(0, explained)
    }

    @Test
    fun theCardIsReadWhenTheRowIsTappedNotWhenItWasBound() {
        val row = row()
        var card = false
        var dialogs = 0
        StreamingCacheStorageRow.bind(row, { card }, { dialogs++ }, { })

        row.onPreferenceClickListener!!.onPreferenceClick(row)
        card = true
        row.onPreferenceClickListener!!.onPreferenceClick(row)

        assertEquals(1, dialogs)
    }
}
