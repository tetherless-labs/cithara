package com.gesaracino.cithara.ui.settings

import android.content.Context
import androidx.preference.ListPreference
import androidx.preference.Preference
import androidx.preference.PreferenceCategory
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith

/** F-002: a list holding a value it does not offer shows "Not set" instead of crashing, and the search survives it. */
@RunWith(AndroidJUnit4::class)
class SafeListSummaryTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val notSet = context.getString(androidx.preference.R.string.not_set)

    private fun list(key: String, value: String?) = ListPreference(context).apply {
        this.key = key
        title = key
        entries = arrayOf("A", "B")
        // One value more than entries, as aa_tab_values once had: "2" has no title.
        entryValues = arrayOf("0", "1", "2")
        summaryProvider = ListPreference.SimpleSummaryProvider.getInstance()
        isPersistent = false
        this.value = value
    }

    @Test
    fun anOfferedValueShowsItsEntry() {
        assertEquals("B", SafeListSummary.provideSummary(list("k", "1")))
    }

    @Test
    fun anOutOfRangeValueShowsNotSet() {
        assertEquals(notSet, SafeListSummary.provideSummary(list("k", "2")))
        assertEquals(notSet, SafeListSummary.provideSummary(list("k", "15")))
        assertEquals(notSet, SafeListSummary.provideSummary(list("k", null)))
    }

    @Test
    fun aListWithoutEntriesShowsNotSet() {
        val pref = list("k", "1").apply { entries = null }
        assertEquals(notSet, SafeListSummary.provideSummary(pref))
    }

    @Test
    fun theSimpleSummaryWouldHaveThrownForTheSameValue() {
        val pref = list("k", "2")
        var threw = false
        try {
            pref.summary
        } catch (_: RuntimeException) {
            threw = true
        }
        assertEquals("the AndroidX provider throws, which is the defect", true, threw)
    }

    @Test
    fun applyToReplacesOnlyTheSimpleProviders() {
        val screen = PreferenceManager(context).createPreferenceScreen(context)
        val category = PreferenceCategory(context).apply { key = "c" }
        screen.addPreference(category)
        val simple = list("simple", "2")
        val own = Preference.SummaryProvider<ListPreference> { "mine" }
        val custom = list("custom", "2").apply { summaryProvider = own }
        category.addPreference(simple)
        category.addPreference(custom)

        SafeListSummary.applyTo(screen)

        assertEquals(notSet, simple.summary)
        assertSame(own, custom.summaryProvider)
        assertEquals("mine", custom.summary)
    }

    @Test
    fun theSearchTreeReadsAListWithAnOutOfRangeValue() {
        val screen = PreferenceManager(context).createPreferenceScreen(context)
        screen.addPreference(list("androidauto_first_tab", "2"))
        SafeListSummary.applyTo(screen)

        val node = SettingsNode.from(screen)

        assertEquals(notSet, node.children.single().summary)
    }

    @Test
    fun theSearchTreeToleratesASummaryThatThrows() {
        val screen = PreferenceManager(context).createPreferenceScreen(context)
        // The AndroidX provider, left in place, throws for this value.
        screen.addPreference(list("bad", "2"))
        screen.addPreference(Preference(context).apply { key = "fine"; title = "Fine"; summary = "ok" })

        val node = SettingsNode.from(screen)

        assertNull(node.children[0].summary)
        assertEquals("bad", node.children[0].key)
        assertEquals("ok", node.children[1].summary)
    }
}
