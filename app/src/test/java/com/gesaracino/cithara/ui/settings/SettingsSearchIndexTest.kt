package com.gesaracino.cithara.ui.settings

import com.gesaracino.cithara.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.text.Normalizer
import java.util.Locale

class SettingsSearchIndexTest {
    private fun setting(title: String?, key: String?, summary: String? = null) =
        SettingsNode(title = title, summary = summary, key = key)

    private fun section(title: String, vararg children: SettingsNode) =
        SettingsNode(title = title, children = children.toList(), isSection = true)

    private fun page(key: String, title: String, vararg children: SettingsNode) =
        SettingsNode(title = title, key = key, children = children.toList(), isPage = true)

    private val tree = SettingsNode(
        children = listOf(
            // The main list: cards, then groups with the page rows in them.
            setting("Search settings", "settings_search_bar"),
            section(
                "Your library",
                page(
                    "page_downloads", "Downloads & storage",
                    section(
                        "Downloads",
                        setting("Download only on Wi-Fi", "download_wifi_only", "Wait for Wi-Fi"),
                        SettingsNode(summary = "A note without a title"),
                    ),
                    setting("Delete saved items", "delete_download_storage"),
                ),
                page(
                    "page_streaming", "Streaming & data",
                    section("Quality", setting("Format on Wi-Fi", "audio_transcode_format_wifi", "Original")),
                    section("Mobile data", setting("Mobile data notice", "wifi_only")),
                    section("Cache", setting("Size of artwork cache", "image_cache_size")),
                    section("Zürich", setting("Café mode", "cafe")),
                ),
            ),
            setting("Sign out", "settings_sign_out"),
        ),
    )

    private val index = SettingsSearchIndex(tree)

    @Test
    fun findsASettingByItsTitle() {
        val result = index.search("artwork")
        assertEquals(listOf("image_cache_size"), result.map { it.key })
    }

    @Test
    fun findsASettingByItsSummary() {
        val result = index.search("original")
        assertEquals(listOf("audio_transcode_format_wifi"), result.map { it.key })
    }

    @Test
    fun ignoresCaseAndAccents() {
        assertEquals(listOf("cafe"), index.search("CAFE").map { it.key })
        assertEquals(listOf("cafe"), index.search("café").map { it.key })
        assertEquals(listOf("cafe"), index.search("cafÉ").map { it.key })
    }

    @Test
    fun titleMatchesComeBeforeSummaryMatches() {
        // "wi-fi" is in the title of two settings and in the summary of one that comes first.
        val tree = SettingsNode(children = listOf(
            page("page_a", "A",
                setting("Only on a trusted network", "first", "Applies on Wi-Fi"),
                setting("Pre-cache on Wi-Fi only", "second"),
            ),
        ))
        assertEquals(listOf("second", "first"), SettingsSearchIndex(tree).search("wi-fi").map { it.key })
    }

    @Test
    fun anEmptyQueryFindsNothing() {
        assertTrue(index.search("").isEmpty())
        assertTrue(index.search("   ").isEmpty())
    }

    @Test
    fun aQueryThatMatchesNothingFindsNothing() {
        assertTrue(index.search("no such setting").isEmpty())
    }

    @Test
    fun theBreadcrumbIsThePageAndTheSection() {
        val wifi = index.search("download only").single()
        assertEquals("page_downloads", wifi.pageKey)
        assertEquals("Downloads & storage", wifi.pageTitle)
        assertEquals("Downloads", wifi.sectionTitle)
        assertEquals("Downloads & storage › Downloads", wifi.breadcrumb)
    }

    @Test
    fun aSettingOutsideAnySectionHasOnlyThePageInItsBreadcrumb() {
        val delete = index.search("delete").single()
        assertNull(delete.sectionTitle)
        assertEquals("Downloads & storage", delete.breadcrumb)
    }

    @Test
    fun onlySettingsInsidePagesAreIndexedAndOnlyThoseWithATitle() {
        val keys = index.entries.map { it.key }
        // Not the search bar or sign out on the main list, and not the row that has no title.
        assertEquals(
            listOf("download_wifi_only", "delete_download_storage", "audio_transcode_format_wifi",
                "wifi_only", "image_cache_size", "cafe"),
            keys,
        )
    }

    @Test
    fun aSettingRemovedByAFlavorIsNotFound() {
        // The flavor rules remove a page or section from the tree before the index is built.
        val without = SettingsNode(children = tree.children.map { group ->
            group.copy(children = group.children.filterNot { it.key == "page_streaming" })
        })
        val flavored = SettingsSearchIndex(without)
        assertTrue(flavored.search("streaming").isEmpty())
        assertTrue(flavored.search("artwork").isEmpty())
        assertEquals(listOf("download_wifi_only"), flavored.search("wi-fi").map { it.key })
    }

    @Test
    fun aRowThePageHidesCarriesItsReasonAndTapsTheControllingRow() {
        val tree = SettingsNode(children = listOf(
            page("page_sound", "Sound",
                section("Equalizer",
                    setting("Select an equalizer to use", "selected_equalizer"),
                    setting("Import parametric profile", "parametric_eq_import"),
                ),
            ),
            page("page_about", "About",
                setting("Clear server log", "server_log_clear"),
                setting("Music library", "active_music_folder_id"),
            ),
        ))
        val state = SettingsVisibilityState(
            selectedEqualizer = 0, serverLogEnabled = false, lanRemoteEnabled = false,
            musicFolderCount = 1, libraryFilterActive = false,
        )
        val index = SettingsSearchIndex(tree, hiddenRule = { SettingsVisibility.hiddenRule(it, state) })

        val parametric = index.search("parametric").single()
        assertEquals(R.string.settings_search_shown_eq_parametric, parametric.hiddenReason)
        assertEquals("selected_equalizer", parametric.scrollKey)
        assertEquals("parametric_eq_import", parametric.key)
        assertEquals("page_sound", parametric.pageKey)

        assertEquals("server_log_enabled", index.search("server log").single().scrollKey)
        // The music library has no other row to point at: the page itself opens.
        val library = index.search("music library").single()
        assertEquals(R.string.settings_search_shown_music_library, library.hiddenReason)
        assertNull(library.scrollKey)
    }

    @Test
    fun aRowThePageShowsIsUnchanged() {
        val tree = SettingsNode(children = listOf(
            page("page_sound", "Sound", setting("Import parametric profile", "parametric_eq_import")),
        ))
        val state = SettingsVisibilityState(3, false, false, null, false)
        val entry = SettingsSearchIndex(tree, hiddenRule = { SettingsVisibility.hiddenRule(it, state) })
            .search("parametric").single()
        assertNull(entry.hiddenReason)
        assertEquals("parametric_eq_import", entry.scrollKey)
    }

    @Test
    fun usesTheNormalizerItIsGiven() {
        val strict = SettingsSearchIndex(tree) { it.lowercase(Locale.ROOT) }
        assertTrue(strict.search("cafe").isEmpty())
        assertEquals(listOf("cafe"), strict.search("café").map { it.key })
        // The default one is the app's own: NFD without marks, lower case.
        val nfd = Normalizer.normalize("é", Normalizer.Form.NFD)
        assertEquals(listOf("cafe"), index.search("caf$nfd").map { it.key })
    }

    /** The English and Italian summaries of the server-wait row, read from the resource files. */
    private fun waitSummary(valuesDir: String, name: String): String {
        val root = listOf(".", "app").map { java.io.File(it) }.first { java.io.File(it, "src/main/res").isDirectory }
        val xml = java.io.File(root, "src/main/res/$valuesDir/strings.xml").readText()
        return Regex("<string name=\"$name\">(.*?)</string>").find(xml)!!.groupValues[1]
    }

    @Test
    fun theServerWaitRowIsFoundByTimeoutAndPingInEnglishAndItalian() {
        for ((dir, words) in listOf("values" to listOf("timeout", "ping"), "values-it" to listOf("timeout", "ping"))) {
            for (name in listOf("settings_server_wait_summary", "settings_server_wait_summary_value")) {
                val summary = waitSummary(dir, name).replace("%1\$d", "2")
                val tree = SettingsNode(children = listOf(
                    page("page_network", "Network", setting("Server response wait", "network_ping_timeout_base", summary)),
                ))
                for (word in words) {
                    assertEquals("$dir $name $word", listOf("network_ping_timeout_base"),
                        SettingsSearchIndex(tree).search(word).map { it.key })
                }
            }
        }
    }
}
