package com.gesaracino.cithara.i18n

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import java.nio.file.Files
import javax.xml.parsers.DocumentBuilderFactory

/**
 * Protects the texts Cithara gives the car (Android Auto messages): they are in every language file, take the same
 * placeholders as the base text, and are short enough for a one-line pill or row.
 *
 * Limits (characters of the text with its placeholders at a realistic size: a server name 12, a number 3):
 * - 80 for every language except Japanese, 30 for Japanese (a character is wider), 120 everywhere as a hard cap;
 * - a text over its limit must be listed in [OVER_LIMIT] with its exact length. The test fails when a new text goes
 *   over without being listed, and when a listed text changes length or comes back under the limit.
 *
 * The player-error sentences are what the car shows for a failed song: "player_error_with_reason" with each reason
 * sentence in its place, and "player_error_offline" alone.
 *
 * The 19 string files are the base file and 18 `values-*` folders; `values-zh-rCN` is a link to `values-zh` and is
 * skipped.
 */
class CarMessageTextsTest {

    private val resDir = File(if (File("src/main/res").isDirectory) "src/main/res" else "app/src/main/res")

    private val placeholder = Regex("""%(\d+\$)?[sd]""")

    private class Text(val folder: String, val name: String, val raw: String)

    /** Texts of one file, by name, as written (escapes kept). */
    private fun strings(folder: String): Map<String, String> {
        val root = DocumentBuilderFactory.newInstance().newDocumentBuilder()
            .parse(File(resDir, "$folder/strings.xml")).documentElement
        val out = HashMap<String, String>()
        for (i in 0 until root.childNodes.length) {
            val node = root.childNodes.item(i)
            if (node is Element && node.tagName == "string") out[node.getAttribute("name")] = node.textContent
        }
        return out
    }

    private val folders: List<String> = resDir.listFiles()!!
        .filter { it.isDirectory && it.name.startsWith("values") && File(it, "strings.xml").exists() }
        .filter { !Files.isSymbolicLink(it.toPath()) }
        .map { it.name }
        .sorted()

    private val files: Map<String, Map<String, String>> by lazy { folders.associateWith(::strings) }

    private fun unescape(raw: String): String =
        raw.replace("\\'", "'").replace("\\\"", "\"").replace("\\n", "\n").replace("\\@", "@")

    /** [raw] as the car would show it, each placeholder replaced by a value of a realistic size. */
    private fun realistic(raw: String): String =
        placeholder.replace(unescape(raw)) { if (it.value.endsWith("d")) "123" else "x".repeat(12) }

    private fun placeholdersOf(raw: String): List<String> = placeholder.findAll(raw).map { it.value }.sorted().toList()

    private val carTexts = listOf(
        "aa_sign_in_message", "session_trial_ended", "aa_open_app_action", "aa_downloads_still_work",
        "download_title_section", "home_mix_failed", "search_suggestion_no_results",
        "bottom_sheet_generating_instant_mix", "favorite_save_failure", "player_error_offline",
        "search_offline_no_match", "search_server_silent_no_match", "search_server_silent_no_match_no_name",
        // the titles of the offline sheet that the car shows (OfflineStatusText: no network, unreachable of every
        // cause, gateway error, not a Subsonic answer), with and without the server's name
        "offline_sheet_network_title",
        "offline_sheet_server_title", "offline_sheet_server_title_no_server",
        "offline_sheet_host_title", "offline_sheet_host_title_no_server",
        "offline_sheet_tls_title", "offline_sheet_tls_title_no_server",
        "offline_sheet_problem_title", "offline_sheet_problem_title_no_server",
        "offline_sheet_not_subsonic_title", "offline_sheet_not_subsonic_title_no_server",
    )

    private val reasons = listOf(
        "player_error_access_refused", "player_error_not_on_server", "player_error_unsupported_format",
        "player_error_other", "playback_signin_problem", "playback_server_error_code",
    )

    /** What the limits apply to: the name of the text, and the car text with placeholders at a realistic size. */
    private fun measured(folder: String): Map<String, String> {
        val file = files.getValue(folder)
        val out = LinkedHashMap<String, String>()
        for (name in carTexts) out[name] = realistic(file.getValue(name))
        for (reason in reasons) {
            val sentence = realistic(file.getValue(reason))
            out["player_error_with_reason+$reason"] =
                placeholder.replace(unescape(file.getValue("player_error_with_reason"))) { sentence }
        }
        return out
    }

    @Test
    fun theNineteenFilesAreFound() {
        assertEquals(19, folders.size)
        assertTrue("the base file is one of them", "values" in folders)
        assertTrue("the linked folder is skipped", "values-zh-rCN" !in folders)
    }

    @Test
    fun everyCarTextIsInEveryFileWithTheBasePlaceholders() {
        val base = files.getValue("values")
        val problems = ArrayList<String>()
        for (folder in folders) {
            val file = files.getValue(folder)
            for (name in carTexts + reasons + "player_error_with_reason") {
                val text = file[name]
                if (text == null) {
                    problems += "$folder: $name is missing"
                } else if (text.isBlank()) {
                    problems += "$folder: $name is empty"
                } else if (placeholdersOf(text) != placeholdersOf(base.getValue(name))) {
                    problems += "$folder: $name has placeholders ${placeholdersOf(text)}, the base has ${placeholdersOf(base.getValue(name))}"
                }
            }
        }
        assertTrue(problems.joinToString("\n"), problems.isEmpty())
    }

    @Test
    fun theTextsFitTheirLimitOrAreListedWithTheirExactLength() {
        val problems = ArrayList<String>()
        val seen = HashSet<Pair<String, String>>()
        for (folder in folders) {
            for ((name, text) in measured(folder)) {
                // The reason sentences are shown only as the car's persistent full-screen error, never as a one-shot pill.
                val limit = when {
                    name.startsWith("player_error_with_reason+") -> PERSISTENT_LIMIT
                    folder == "values-ja" -> JAPANESE_LIMIT
                    else -> LIMIT
                }
                val length = text.length
                if (length > HARD_CAP) problems += "$folder: $name is $length characters, over the hard cap $HARD_CAP"
                val listed = OVER_LIMIT[folder to name]
                if (length > limit) {
                    seen += folder to name
                    if (listed == null) problems += "$folder: $name is $length characters, over $limit, and is not listed"
                    else if (listed != length) problems += "$folder: $name is $length characters, the list says $listed"
                }
            }
        }
        for (entry in OVER_LIMIT.keys) {
            if (entry !in seen) problems += "${entry.first}: ${entry.second} is listed but no longer over its limit"
        }
        assertTrue(problems.joinToString("\n"), problems.isEmpty())
    }

    private companion object {
        const val LIMIT = 80
        const val JAPANESE_LIMIT = 30
        const val PERSISTENT_LIMIT = 120
        const val HARD_CAP = 120

        /**
         * Texts over their limit, with their exact length. Not edited by this work:
         * - the offline-sheet sentences and the three search texts are phone strings, shared with the phone's
         *   screens, so they may not be shortened for the car;
         * - the `player_error_with_reason` sentences are the car's persistent full-screen error (limit 120 in every
         *   language), so they are not in this list.
         * Japanese sign-in (34) and trial (48) are car-only and are as short as the meaning allows.
         */
        val OVER_LIMIT: Map<Pair<String, String>, Int> = mapOf(
            // Japanese (limit 30)
            ("values-ja" to "aa_sign_in_message") to 34,
            ("values-ja" to "session_trial_ended") to 48,
            ("values-ja" to "offline_sheet_not_subsonic_title") to 32,
            ("values-ja" to "search_offline_no_match") to 31,
            ("values-ja" to "search_server_silent_no_match") to 46,
            ("values-ja" to "search_server_silent_no_match_no_name") to 37,
        )
    }
}
