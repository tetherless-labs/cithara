package com.gesaracino.cithara.util

import android.content.Context
import android.os.Bundle
import androidx.fragment.app.FragmentActivity
import androidx.preference.ListPreference
import androidx.preference.PreferenceFragmentCompat
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.App
import com.gesaracino.cithara.R
import com.gesaracino.cithara.testutil.FakeSharedPreferences
import com.gesaracino.cithara.ui.settings.SettingsPagesTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * UX-051: the cover size is three settings (lists, pages, the player), each with a default that the
 * app reads even before the Settings screen was opened, and the old single `image_size` is
 * migrated once and stays readable in an old backup.
 */
@RunWith(AndroidJUnit4::class)
class ImageSizeSettingsTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val prefs get() = App.getInstance().preferences

    private val newKeys = listOf(Preferences.IMAGE_SIZE_LIST, Preferences.IMAGE_SIZE_PAGE, Preferences.IMAGE_SIZE_PLAYER)

    // ---- the defaults

    @Test
    fun theKeysAreTheDocumentedOnesAndTheOldKeyIsKept() {
        assertEquals("image_size_list", Preferences.IMAGE_SIZE_LIST)
        assertEquals("image_size_page", Preferences.IMAGE_SIZE_PAGE)
        assertEquals("image_size_player", Preferences.IMAGE_SIZE_PLAYER)
        assertEquals("image_size", Preferences.LEGACY_IMAGE_SIZE)
    }

    @Test
    fun withNothingStoredEachSettingReturnsItsDefault() {
        for (key in newKeys + Preferences.LEGACY_IMAGE_SIZE) assertFalse(key, prefs.contains(key))

        assertEquals(300, Preferences.getListImageSize())
        assertEquals(500, Preferences.getPageImageSize())
        assertEquals(500, Preferences.getPlayerImageSize())
    }

    @Test
    fun theDefaultsInTheXmlAreTheOnesTheGettersFallBackTo() {
        val declared = declaredDefaults()

        assertEquals(Preferences.DEFAULT_LIST_IMAGE_SIZE.toString(), declared[Preferences.IMAGE_SIZE_LIST])
        assertEquals(Preferences.DEFAULT_PAGE_IMAGE_SIZE.toString(), declared[Preferences.IMAGE_SIZE_PAGE])
        assertEquals(Preferences.DEFAULT_PLAYER_IMAGE_SIZE.toString(), declared[Preferences.IMAGE_SIZE_PLAYER])
        // With nothing stored, the getters return those defaults.
        assertEquals(declared.getValue(Preferences.IMAGE_SIZE_LIST).toInt(), Preferences.getListImageSize())
        assertEquals(declared.getValue(Preferences.IMAGE_SIZE_PAGE).toInt(), Preferences.getPageImageSize())
        assertEquals(declared.getValue(Preferences.IMAGE_SIZE_PLAYER).toInt(), Preferences.getPlayerImageSize())
        // The old single setting is not on the screen any more.
        assertFalse(Preferences.LEGACY_IMAGE_SIZE in declared)
    }

    @Test
    fun everyDefaultIsOneOfTheEntriesOfItsList() {
        val values = arrayValues("pref_image_size_values")
        assertEquals(listOf("-1", "500", "300"), values)
        for (key in newKeys) assertTrue(key, declaredDefaults().getValue(key) in values)
    }

    @Test
    fun theSettingsScreenStoresTheSameDefaultsTheGettersAlreadyReturned() {
        PreferenceManager.setDefaultValues(context, R.xml.global_preferences, true)

        assertEquals("300", prefs.getString(Preferences.IMAGE_SIZE_LIST, null))
        assertEquals("500", prefs.getString(Preferences.IMAGE_SIZE_PAGE, null))
        assertEquals("500", prefs.getString(Preferences.IMAGE_SIZE_PLAYER, null))
        assertEquals(300, Preferences.getListImageSize())
        assertEquals(500, Preferences.getPageImageSize())
        assertEquals(500, Preferences.getPlayerImageSize())
        assertFalse("the old key is never written", prefs.contains(Preferences.LEGACY_IMAGE_SIZE))
    }

    @Test
    fun theSettingsPageShowsLowForListsAndMediumForPagesAndThePlayerPreselected() {
        val activity = Robolectric.buildActivity(FragmentActivity::class.java).setup().get()
        val fragment = SettingsPagesTest.PageHost().apply {
            arguments = Bundle().apply { putString(PreferenceFragmentCompat.ARG_PREFERENCE_ROOT, "page_streaming") }
        }
        activity.supportFragmentManager.beginTransaction().add(fragment, null).commitNow()

        val screen = fragment.preferenceScreen
        fun list(key: String) = screen.findPreference<ListPreference>(key)!!
        assertEquals("Cover size in lists", list(Preferences.IMAGE_SIZE_LIST).title)
        assertEquals("Cover size on pages", list(Preferences.IMAGE_SIZE_PAGE).title)
        assertEquals("Cover size in the player", list(Preferences.IMAGE_SIZE_PLAYER).title)
        assertEquals("Low", list(Preferences.IMAGE_SIZE_LIST).summary)
        assertEquals("Medium", list(Preferences.IMAGE_SIZE_PAGE).summary)
        assertEquals("Medium", list(Preferences.IMAGE_SIZE_PLAYER).summary)
        assertNull(screen.findPreference<ListPreference>(Preferences.LEGACY_IMAGE_SIZE))
    }

    // ---- the migration of the old setting

    private fun store(vararg entries: Pair<String, String>) = FakeSharedPreferences().apply {
        edit().apply { entries.forEach { (key, value) -> putString(key, value) } }.commit()
    }

    @Test
    fun anOldChoiceOfMediumOrLowIsCopiedIntoEachNewSettingAndTheOldKeyGoes() {
        for (old in listOf("500", "300")) {
            val p = store(Preferences.LEGACY_IMAGE_SIZE to old)

            assertEquals(newKeys, ImageSizeMigration.migrate(p))

            for (key in newKeys) assertEquals(old, p.getString(key, null))
            assertFalse(p.contains(Preferences.LEGACY_IMAGE_SIZE))
        }
    }

    @Test
    fun anOldHighIsTheOldDefaultSoItCountsAsNotChosen() {
        val p = store(Preferences.LEGACY_IMAGE_SIZE to "-1")

        assertEquals(emptyList<String>(), ImageSizeMigration.migrate(p))

        for (key in newKeys) assertFalse(key, p.contains(key))
        assertFalse(p.contains(Preferences.LEGACY_IMAGE_SIZE))
    }

    @Test
    fun aNewSettingThatIsAlreadyStoredWins() {
        val p = store(
            Preferences.LEGACY_IMAGE_SIZE to "500",
            Preferences.IMAGE_SIZE_LIST to "-1",
            Preferences.IMAGE_SIZE_PLAYER to "300",
        )

        assertEquals(listOf(Preferences.IMAGE_SIZE_PAGE), ImageSizeMigration.migrate(p))

        assertEquals("-1", p.getString(Preferences.IMAGE_SIZE_LIST, null))
        assertEquals("500", p.getString(Preferences.IMAGE_SIZE_PAGE, null))
        assertEquals("300", p.getString(Preferences.IMAGE_SIZE_PLAYER, null))
    }

    @Test
    fun theMigrationRunsOnce() {
        val p = store(Preferences.LEGACY_IMAGE_SIZE to "300")
        ImageSizeMigration.migrate(p)
        // The user then picks a size for lists; a second start must not undo it.
        p.edit().putString(Preferences.IMAGE_SIZE_LIST, "500").commit()

        assertEquals(emptyList<String>(), ImageSizeMigration.migrate(p))

        assertEquals("500", p.getString(Preferences.IMAGE_SIZE_LIST, null))
        assertEquals("300", p.getString(Preferences.IMAGE_SIZE_PAGE, null))
    }

    @Test
    fun withoutTheOldSettingNothingChanges() {
        val p = FakeSharedPreferences()

        assertEquals(emptyList<String>(), ImageSizeMigration.migrate(p))

        assertTrue(p.all.isEmpty())
    }

    @Test
    fun anOldValueItDoesNotKnowIsDroppedWithoutACrash() {
        for (junk in listOf("high", "", "250", "500 ")) {
            val p = store(Preferences.LEGACY_IMAGE_SIZE to junk)
            assertEquals(emptyList<String>(), ImageSizeMigration.migrate(p))
            assertTrue(junk, p.all.isEmpty())
        }
        // Not even a string: the key is not read anywhere else, so it goes.
        val p = FakeSharedPreferences().apply { edit().putInt(Preferences.LEGACY_IMAGE_SIZE, 500).commit() }
        assertEquals(emptyList<String>(), ImageSizeMigration.migrate(p))
        assertTrue(p.all.isEmpty())
    }

    @Test
    fun theMigrationOfTheRealPreferencesChangesWhatTheGettersReturn() {
        prefs.edit().putString(Preferences.LEGACY_IMAGE_SIZE, "300").commit()
        assertEquals("the old key alone changes nothing before the migration", 500, Preferences.getPageImageSize())

        ImageSizeMigration.runIfNeeded(prefs)

        assertEquals(300, Preferences.getListImageSize())
        assertEquals(300, Preferences.getPageImageSize())
        assertEquals(300, Preferences.getPlayerImageSize())
        assertFalse(prefs.contains(Preferences.LEGACY_IMAGE_SIZE))
    }

    @Test
    fun theOldDefaultTheSettingsScreenStoredNoLongerMakesPagesAndThePlayerOriginal() {
        // An install where the user opened the old Settings screen: "-1" stored as the default.
        prefs.edit().putString(Preferences.LEGACY_IMAGE_SIZE, "-1").commit()

        ImageSizeMigration.runIfNeeded(prefs)

        assertEquals(300, Preferences.getListImageSize())
        assertEquals(500, Preferences.getPageImageSize())
        assertEquals(500, Preferences.getPlayerImageSize())
    }

    // ---- the settings backup

    private fun backup(body: String) = """{"format":"cithara-settings","version":1,"settings":{$body}}"""

    @Test
    fun theBackupHoldsTheThreeNewSettingsAndNotTheOldOne() {
        val keys = SettingsBackup.keys(context)

        for (key in newKeys) assertTrue(key, key in keys)
        assertFalse(Preferences.LEGACY_IMAGE_SIZE in keys)

        val stored = FakeSharedPreferences().apply {
            edit().putString(Preferences.IMAGE_SIZE_LIST, "-1")
                .putString(Preferences.IMAGE_SIZE_PAGE, "300")
                .putString(Preferences.IMAGE_SIZE_PLAYER, "500")
                .putString(Preferences.LEGACY_IMAGE_SIZE, "300").commit()
        }
        val json = SettingsBackup.exportSettings(stored, keys)
        assertFalse("the old key is not exported", json.contains("\"image_size\""))

        val restored = FakeSharedPreferences()
        assertEquals(3, SettingsBackup.importSettings(json, restored, keys))
        assertEquals("-1", restored.getString(Preferences.IMAGE_SIZE_LIST, null))
        assertEquals("300", restored.getString(Preferences.IMAGE_SIZE_PAGE, null))
        assertEquals("500", restored.getString(Preferences.IMAGE_SIZE_PLAYER, null))
        assertFalse(restored.contains(Preferences.LEGACY_IMAGE_SIZE))
    }

    @Test
    fun theBackupSkipsASizeTheListDoesNotOffer() {
        val keys = SettingsBackup.keys(context)

        val values = SettingsBackup.fromJson(backup(""""image_size_list":"250","image_size_page":"300""""), keys)!!

        assertEquals(mapOf("image_size_page" to "300"), values)
    }

    @Test
    fun anOldBackupWithOnlyTheOldSizeSetsTheThreeNewOnes() {
        val keys = SettingsBackup.keys(context)

        for (old in listOf("500", "300")) {
            val values = SettingsBackup.fromJson(backup(""""image_size":"$old""""), keys)!!
            assertEquals(newKeys.associateWith { old }, values)
        }
    }

    @Test
    fun anOldBackupWithTheOldDefaultSetsNothing() {
        val keys = SettingsBackup.keys(context)

        assertEquals(emptyMap<String, Any>(), SettingsBackup.fromJson(backup(""""image_size":"-1""""), keys))
        assertEquals(emptyMap<String, Any>(), SettingsBackup.fromJson(backup(""""image_size":"250""""), keys))
        assertEquals(emptyMap<String, Any>(), SettingsBackup.fromJson(backup(""""image_size":500"""), keys))
    }

    @Test
    fun aBackupThatHoldsANewSizeKeepsItAndTheOldSizeFillsTheRest() {
        val keys = SettingsBackup.keys(context)

        val values = SettingsBackup.fromJson(backup(""""image_size":"500","image_size_player":"-1","wifi_only":true"""), keys)!!

        assertEquals(
            mapOf("image_size_list" to "500", "image_size_page" to "500", "image_size_player" to "-1", "wifi_only" to true),
            values,
        )
    }

    @Test
    fun importingAnOldBackupOverridesTheDefaultsTheSettingsScreenStored() {
        val keys = SettingsBackup.keys(context)
        val device = FakeSharedPreferences().apply {
            edit().putString(Preferences.IMAGE_SIZE_LIST, "300")
                .putString(Preferences.IMAGE_SIZE_PAGE, "500")
                .putString(Preferences.IMAGE_SIZE_PLAYER, "500").commit()
        }

        assertEquals(3, SettingsBackup.importSettings(backup(""""image_size":"300""""), device, keys))

        for (key in newKeys) assertEquals(key, "300", device.getString(key, null))
        assertFalse(device.contains(Preferences.LEGACY_IMAGE_SIZE))
    }

    @Test
    fun anOldBackupInThePredecessorFormatIsReadTheSameWay() {
        val keys = SettingsBackup.keys(context)
        val json = """{"format":"tempus-settings","version":1,"settings":{"image_size":"300"}}"""

        assertEquals(newKeys.associateWith { "300" }, SettingsBackup.fromJson(json, keys))
        assertNull(SettingsBackup.fromJson("""{"format":"x","version":1,"settings":{"image_size":"300"}}""", keys))
    }

    // ---- reading the XML

    private val res = File("src/main/res")

    private fun parse(path: String): Element =
        DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
            .newDocumentBuilder().parse(File(res, path)).documentElement

    private fun Element.attr(name: String): String? =
        (0 until attributes.length).map { attributes.item(it) }
            .firstOrNull { (it.localName ?: it.nodeName) == name }?.nodeValue

    private fun descendants(root: Element): List<Element> {
        val nodes = root.getElementsByTagName("*")
        return (0 until nodes.length).map { nodes.item(it) as Element }
    }

    /** The `defaultValue` of every preference that declares a key and a default in global_preferences.xml. */
    private fun declaredDefaults(): Map<String, String> =
        descendants(parse("xml/global_preferences.xml"))
            .filter { it.attr("key") != null && it.attr("defaultValue") != null }
            .associate { it.attr("key")!! to it.attr("defaultValue")!! }

    private fun arrayValues(name: String): List<String> =
        descendants(parse("values/arrays.xml")).first { it.tagName == "string-array" && it.attr("name") == name }
            .let { array -> descendants(array).map { it.textContent.trim() } }
}
