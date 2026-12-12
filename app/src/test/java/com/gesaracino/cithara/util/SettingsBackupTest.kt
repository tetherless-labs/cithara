package com.gesaracino.cithara.util

import com.gesaracino.cithara.util.SettingsBackup.Declared
import com.gesaracino.cithara.util.SettingsBackup.Spec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

class SettingsBackupTest {

    // Built from the app's own preference XML and arrays, the same way SettingsBackup.keys does
    // on a device, so these tests cover what a real export contains.
    private val keys: Map<String, Spec> by lazy { realKeys() }

    private val stored = mapOf(
        "theme" to "dark",
        "dark_theme_black" to true,
        "dynamic_color_accent" to false,
        "color_accent" to "HEX:#FF1976D2",
        "language" to "de-DE",
        "wifi_only" to true,
        "tile_size" to "3",
        "selected_equalizer" to "1",
        "loudness_preamp" to -3,
        "number_tracks_keep_in_queue" to 40,
        "network_ping_timeout_base" to "5",
        "password" to "secret",
        "token" to "abc",
    )

    private fun settings(body: String) = """{"format":"cithara-settings","version":1,"settings":{$body}}"""

    @Test
    fun exportsTheThemeScreen() {
        val json = SettingsBackup.toJson(stored, keys)
        val imported = SettingsBackup.fromJson(json, keys)!!
        assertEquals("dark", imported["theme"])
        assertEquals(true, imported["dark_theme_black"])
        assertEquals(false, imported["dynamic_color_accent"])
        assertEquals("HEX:#FF1976D2", imported["color_accent"])
    }

    @Test
    fun keysCoverTheSettingsScreen() {
        for (key in listOf("language", "selected_equalizer", "replay_gain_mode", "loudness_preamp",
                "wifi_only", "download_wifi_only", "lan_remote_enabled", "network_ping_timeout_base")) {
            assertTrue(key, key in keys)
        }
        // Every list on the screen gets its values from the XML, except the ones filled in at runtime.
        val lists = declared().filter { it.tag == "ListPreference" }.map { it.key }
        assertEquals(setOf("active_music_folder_id"), lists.toSet() - keys.keys)
    }

    @Test
    fun leavesOutDeviceSpecificAndNonSettingKeys() {
        for (key in listOf("active_music_folder_id", "streaming_cache_storage", "download_storage",
                "settings_export", "password", "token")) {
            assertFalse(key, key in keys)
        }
        val json = SettingsBackup.toJson(stored, keys)
        assertFalse(json.contains("secret"))
        assertFalse(json.contains("token"))
    }

    // Download storage is not in a backup, so a backup made while the SD card choice existed
    // cannot bring it back: it never reaches the stored value, which stays what this device has.
    @Test
    fun aBackupCannotRestoreTheRemovedSdCardDownloadStorage() {
        val json = settings(""""download_storage":"1","download_directory_uri":"content://x","tile_size":"3"""")

        assertEquals(mapOf("tile_size" to "3"), SettingsBackup.fromJson(json, keys))
    }

    // AOS-12: the Radio stations section of Home was removed. The Home layout is not a setting a
    // backup holds, so a backup that names the section (the layout, or a key of its own) restores
    // nothing about it, and an export never writes the layout.
    @Test
    fun aBackupThatNamesTheRemovedRadioStationsSectionRestoresNothingOfIt() {
        val layout = """[{\"id\":\"HOME_SECTOR_RADIO_STATION\",\"sectorTitle\":\"Radio stations\",\"isVisible\":true,\"order\":4}]"""
        val json = settings(""""home_sector_list":"$layout","HOME_SECTOR_RADIO_STATION":true,"tile_size":"3"""")

        assertEquals(mapOf("tile_size" to "3"), SettingsBackup.fromJson(json, keys))
        assertFalse("home_sector_list" in keys)
        assertFalse(SettingsBackup.toJson(mapOf("home_sector_list" to layout, "tile_size" to "3"), keys).contains("HOME_SECTOR"))
    }

    @Test
    fun roundTripsEveryType() {
        val json = SettingsBackup.toJson(stored, keys)
        assertEquals(stored - "password" - "token", SettingsBackup.fromJson(json, keys))
    }

    @Test
    fun importSkipsListValuesTheListDoesNotOffer() {
        val json = settings("""
            "selected_equalizer":"x",
            "theme":"purple",
            "language":"xx-bogus",
            "color_accent":"HEX:nope",
            "tile_size":"3"""")
        assertEquals(mapOf("tile_size" to "3"), SettingsBackup.fromJson(json, keys))
    }

    @Test
    fun importAcceptsEveryValueAListOffers() {
        for (value in listOf("0", "1", "2", "3")) {
            val json = settings(""""selected_equalizer":"$value"""")
            assertEquals(mapOf("selected_equalizer" to value), SettingsBackup.fromJson(json, keys))
        }
        for (value in listOf("DYNAMIC", "HEX:#2E7D32", "HEX:#FFB5076B")) {
            val json = settings(""""color_accent":"$value"""")
            assertEquals(mapOf("color_accent" to value), SettingsBackup.fromJson(json, keys))
        }
    }

    // MEDIA-006: the Settings lists show only the formats the active server produces, but the backup knows the lists of
    // the resources (all five formats), whatever the server: a stored choice is exported as it is and imported as it is.
    @Test
    fun theTranscodeFormatChoicesAreExportedAndImportedUnchangedWhateverTheServer() {
        for (key in listOf("audio_transcode_format_wifi", "audio_transcode_format_mobile", "audio_transcode_format_download")) {
            assertTrue(key, key in keys)
            for (value in listOf("raw", "opus", "aac", "mp3", "flac")) {
                val json = SettingsBackup.toJson(mapOf(key to value), keys)
                assertEquals("$key = $value exported", mapOf(key to value), SettingsBackup.fromJson(json, keys))
                assertEquals("$key = $value imported", mapOf(key to value), SettingsBackup.fromJson(settings(""""$key":"$value""""), keys))
            }
            // A value the list never had is still skipped, as before.
            assertEquals(emptyMap<String, Any>(), SettingsBackup.fromJson(settings(""""$key":"wav""""), keys))
        }
    }

    @Test
    fun importSkipsNumbersOutsideTheSeekBarRange() {
        val json = settings("""
            "loudness_preamp":100,
            "number_tracks_keep_in_queue":5,
            "min_star_rating":1.5,
            "replay_gain_prevent_clipping":true""")
        assertEquals(mapOf("replay_gain_prevent_clipping" to true), SettingsBackup.fromJson(json, keys))
        // The parser is lenient and lets NaN through.
        assertEquals(emptyMap<String, Any>(), SettingsBackup.fromJson(settings(""""loudness_preamp":NaN"""), keys))
        assertEquals(mapOf("loudness_preamp" to -15),
            SettingsBackup.fromJson(settings(""""loudness_preamp":-15"""), keys))
    }

    @Test
    fun importSkipsValuesOfTheWrongType() {
        val json = settings("""
            "theme":1,
            "wifi_only":"yes",
            "tile_size":"3",
            "number_tracks_keep_in_queue":"40"""")
        assertEquals(mapOf("tile_size" to "3"), SettingsBackup.fromJson(json, keys))
    }

    @Test
    fun exportSkipsStoredValuesTheKeyDoesNotAllow() {
        val json = SettingsBackup.toJson(mapOf("theme" to 1, "selected_equalizer" to "x", "wifi_only" to true), keys)
        assertEquals(mapOf("wifi_only" to true), SettingsBackup.fromJson(json, keys))
    }

    // REM-019: a restored "Built-in" or "Parametric" choice needs its data to do anything.
    @Test
    fun exportsAndImportsTheEqualizerData() {
        val equalizer = mapOf(
            "equalizer_enabled" to true,
            "equalizer_band_levels" to "0,300,-200,150,0",
            "parametric_eq_profile" to "Preamp: -6 dB\nFilter 1: ON PK Fc 100 Hz Gain 3 dB Q 1",
            "parametric_eq_name" to "My profile",
        )
        val json = SettingsBackup.toJson(stored + equalizer, keys)
        val settings = com.google.gson.JsonParser.parseString(json).asJsonObject.getAsJsonObject("settings")
        for (key in equalizer.keys) assertTrue(key, settings.has(key))
        assertEquals("cithara-settings", com.google.gson.JsonParser.parseString(json).asJsonObject.get("format").asString)
        assertEquals(1, com.google.gson.JsonParser.parseString(json).asJsonObject.get("version").asInt)

        val imported = SettingsBackup.fromJson(json, keys)!!
        for ((key, value) in equalizer) assertEquals(key, value, imported[key])
    }

    @Test
    fun equalizerDataOfTheWrongTypeOrSizeIsIgnored() {
        val tooBig = "x".repeat(16 * 1024 + 1)
        val json = settings(
            """"equalizer_enabled":"yes","equalizer_band_levels":"a,b","parametric_eq_profile":"$tooBig","parametric_eq_name":5"""
        )
        assertEquals(emptyMap<String, Any>(), SettingsBackup.fromJson(json, keys))
        // The largest profile the Settings importer accepts is still carried.
        val limit = "x".repeat(16 * 1024)
        assertEquals(mapOf("parametric_eq_profile" to limit), SettingsBackup.fromJson(settings(""""parametric_eq_profile":"$limit""""), keys))
    }

    // An older backup has none of the equalizer keys and still imports.
    @Test
    fun aBackupWithoutEqualizerDataStillImports() {
        assertEquals(mapOf("tile_size" to "3"), SettingsBackup.fromJson(settings(""""tile_size":"3""""), keys))
    }

    @Test
    fun exportsTheCitharaFormat() {
        val root = com.google.gson.JsonParser.parseString(SettingsBackup.toJson(mapOf("wifi_only" to true), keys)).asJsonObject
        assertEquals("cithara-settings", root.get("format").asString)
        assertEquals(1, root.get("version").asInt)
    }

    @Test
    fun importsBackupsMadeInThePredecessorFormat() {
        // The compatibility route for backups written before Cithara had its own format.
        val json = """{"format":"tempus-settings","version":1,"settings":{"wifi_only":true}}"""
        assertEquals(mapOf("wifi_only" to true), SettingsBackup.fromJson(json, keys))
    }

    @Test
    fun anOutOfRangePingTimeoutIsNotImported() {
        for (bad in listOf("1073741824", "0", "61", "-1", "", "abc")) {
            val imported = SettingsBackup.fromJson(settings(""""network_ping_timeout_base":"$bad""""), keys)!!
            assertFalse(bad, imported.containsKey("network_ping_timeout_base"))
        }
        for (good in listOf("1", "5", "60")) {
            val imported = SettingsBackup.fromJson(settings(""""network_ping_timeout_base":"$good""""), keys)!!
            assertEquals(good, imported["network_ping_timeout_base"])
        }
    }

    @Test
    fun anOutOfRangeAndroidAutoTabImportsAsTheDefaultInBothFormats() {
        for (format in listOf("cithara-settings", "tempus-settings")) {
            val json = """{"format":"$format","version":1,"settings":{"androidauto_first_tab":"15",
                "androidauto_second_tab":"16","androidauto_third_tab":"13","androidauto_fourth_tab":"-1"}}"""
            val imported = SettingsBackup.fromJson(json, keys)!!
            assertEquals(format, "0", imported["androidauto_first_tab"])
            assertEquals(format, "1", imported["androidauto_second_tab"])
            assertEquals(format, "13", imported["androidauto_third_tab"])
            assertEquals(format, "-1", imported["androidauto_fourth_tab"])
        }
    }

    // F-007: a backup made with the Turkish or Polish translation holds translated ReplayGain modes.
    @Test
    fun aTranslatedReplayGainModeImportsAsTheCanonicalOne() {
        val imported = SettingsBackup.fromJson(settings(""""replay_gain_mode":"parça""""), keys)!!
        assertEquals("track", imported["replay_gain_mode"])
        val off = SettingsBackup.fromJson(settings(""""replay_gain_mode":"wyłączony""""), keys)!!
        assertEquals("disabled", off["replay_gain_mode"])
        // An unknown mode is not skipped any more: the repair rule turns it into the default.
        val loud = SettingsBackup.fromJson(settings(""""replay_gain_mode":"loud""""), keys)!!
        assertEquals("disabled", loud["replay_gain_mode"])
    }

    // F-018: a backup made while "5 minutes" stored 600 imports as 300.
    @Test
    fun anOldPreloadBufferOf600ImportsAsFiveMinutes() {
        val imported = SettingsBackup.fromJson(settings(""""song_preload_buffer":"600""""), keys)!!
        assertEquals("300", imported["song_preload_buffer"])
        val same = SettingsBackup.fromJson(settings(""""song_preload_buffer":"180""""), keys)!!
        assertEquals("180", same["song_preload_buffer"])
    }

    @Test
    fun theAndroidAutoTabValuesMatchTheirTitlesAndTheRepairRule() {
        val values = arrays.getValue("aa_tab_values")
        assertEquals(arrays.getValue("aa_tab_titles").size, values.size)
        for (v in values) assertEquals(v, StoredValueRepair.importedValue("androidauto_first_tab", v))
        assertEquals("0", StoredValueRepair.importedValue("androidauto_first_tab", (values.last().toInt() + 1).toString()))
    }

    @Test
    fun rejectsOtherFilesAndVersions() {
        assertNull(SettingsBackup.fromJson("", keys))
        assertNull(SettingsBackup.fromJson("not json", keys))
        assertNull(SettingsBackup.fromJson("[1,2]", keys))
        assertNull(SettingsBackup.fromJson("""{"settings":{}}""", keys))
        assertNull(SettingsBackup.fromJson("""{"format":null,"settings":{}}""", keys))
        assertNull(SettingsBackup.fromJson("""{"format":"other-settings","version":1,"settings":{}}""", keys))
        assertNull(SettingsBackup.fromJson("""{"format":"cithara-settings","settings":{}}""", keys))
        assertNull(SettingsBackup.fromJson("""{"format":"cithara-settings","version":"invalid","settings":{}}""", keys))
        assertNull(SettingsBackup.fromJson("""{"format":"cithara-settings","version":2,"settings":{}}""", keys))
        assertNull(SettingsBackup.fromJson("""{"format":"cithara-settings","version":1.5,"settings":{}}""", keys))
        assertNull(SettingsBackup.fromJson("""{"format":"cithara-settings","version":"1","settings":{}}""", keys))
        assertNull(SettingsBackup.fromJson("""{"format":"cithara-settings","version":1}""", keys))
        assertNull(SettingsBackup.fromJson("""{"format":"cithara-settings","version":1,"settings":[]}""", keys))
        assertNull(SettingsBackup.fromJson("""{"format":"cithara-settings","version":1,"settings":null}""", keys))
    }

    @Test
    fun skipsMalformedEntries() {
        val json = settings("""
            "theme":"dark",
            "wifi_only":{"value":true},
            "tile_size":["3"],
            "number_tracks_keep_in_queue":null""")
        assertEquals(mapOf("theme" to "dark"), SettingsBackup.fromJson(json, keys))
    }

    @Test
    fun exportsTheBackgroundRefreshSwitchesAsBooleansAndNotTheAppliedSpec() {
        val switches = listOf("library_background_refresh", "library_background_refresh_unmetered_only")
        for (key in switches) {
            assertTrue(key, key in keys)
            // A boolean is exported and imported; a value of another type is not.
            assertEquals(mapOf(key to false), SettingsBackup.fromJson(SettingsBackup.toJson(mapOf(key to false), keys), keys))
            assertEquals(emptyMap<String, Any>(), SettingsBackup.fromJson(SettingsBackup.toJson(mapOf(key to "yes"), keys), keys))
        }
        // The applied schedule is internal state: it is not declared in the XML, so it is never exported.
        assertFalse("library_sync_applied_spec" in keys)
        val json = SettingsBackup.toJson(mapOf(switches[0] to true, "library_sync_applied_spec" to "s1|CONNECTED"), keys)
        assertFalse(json.contains("library_sync_applied_spec"))
        assertFalse(json.contains("s1|CONNECTED"))
    }

    @Test
    fun theNotificationPermissionFlagIsInternalAndNeverExported() {
        assertEquals("notification_permission_asked", Preferences.NOTIFICATION_PERMISSION_ASKED)
        assertFalse(Preferences.NOTIFICATION_PERMISSION_ASKED in keys)
        val json = SettingsBackup.toJson(mapOf(Preferences.NOTIFICATION_PERMISSION_ASKED to true), keys)
        assertFalse(json.contains(Preferences.NOTIFICATION_PERMISSION_ASKED))
    }

    @Test
    fun theBackgroundPlaybackRowAndTheBackgroundStopTimeAreNeverExported() {
        // The row is a plain Preference with persistent="false"; the time is internal state.
        assertEquals("background_stop_checked_at", Preferences.BACKGROUND_STOP_CHECKED_AT)
        for (key in listOf("background_playback", Preferences.BACKGROUND_STOP_CHECKED_AT, "battery_optimization")) {
            assertFalse(key, key in keys)
        }
        val json = SettingsBackup.toJson(
            mapOf(Preferences.BACKGROUND_STOP_CHECKED_AT to 1700000000000L, "background_playback" to true), keys
        )
        assertFalse(json.contains("background"))
    }

    @Test
    fun theBackgroundRefreshSwitchesMatchThePreferencesKeysAndDefaults() {
        assertEquals("library_background_refresh", Preferences.LIBRARY_BACKGROUND_REFRESH)
        assertEquals("library_background_refresh_unmetered_only", Preferences.LIBRARY_BACKGROUND_REFRESH_UNMETERED_ONLY)
        assertEquals("data_saving_mode", Preferences.DATA_SAVING_MODE)
        val xml = parse("xml/global_preferences.xml").descendants().associateBy { it.attr("key") }
        val refresh = xml.getValue(Preferences.LIBRARY_BACKGROUND_REFRESH)
        val unmetered = xml.getValue(Preferences.LIBRARY_BACKGROUND_REFRESH_UNMETERED_ONLY)
        assertEquals("SwitchPreference", refresh.tagName)
        assertEquals("SwitchPreference", unmetered.tagName)
        // The defaults in the XML are the ones `Preferences` falls back to.
        assertEquals("true", refresh.attr("defaultValue"))
        assertEquals("false", unmetered.attr("defaultValue"))
        assertEquals(Preferences.LIBRARY_BACKGROUND_REFRESH, unmetered.attr("dependency"))
    }

    private val res = File("src/main/res")

    // ---- The saved servers in the file (BKP-1)

    private fun aServer(id: String = "id-1", user: String = "alice", address: String = "https://music.example.org") =
        com.gesaracino.cithara.model.Server(
            id, "Home", user, "fake-password-123", address, 1L, true, "my-cert-alias",
            "Authorization: Basic abc\nX-Trace: on",
        )

    private fun ids(vararg ids: String): () -> String {
        val queue = ArrayDeque(ids.toList())
        return { queue.removeFirst() }
    }

    @Test
    fun theExportHasTheServersBesideTheSettingsAndStaysAtVersion1() {
        val json = SettingsBackup.toJson(mapOf("wifi_only" to true), keys, listOf(aServer()))

        val root = com.google.gson.JsonParser.parseString(json).asJsonObject
        assertEquals("cithara-settings", root.get("format").asString)
        assertEquals(1, root.get("version").asInt)
        assertEquals(true, root.getAsJsonObject("settings").get("wifi_only").asBoolean)
        val server = root.getAsJsonArray("servers").single().asJsonObject
        assertEquals("alice", server.get("username").asString)
        assertEquals("X-Trace: on", server.get("customHeaders").asString)
        assertFalse(json.contains("fake-password-123"))
        assertFalse(json.contains("my-cert-alias"))
        assertFalse(json.contains("id-1"))
        assertFalse(json.contains("Authorization"))
    }

    @Test
    fun theExportWithoutServersHasAnEmptyArray() {
        val root = com.google.gson.JsonParser.parseString(SettingsBackup.toJson(mapOf("wifi_only" to true), keys)).asJsonObject
        assertEquals(0, root.getAsJsonArray("servers").size())
    }

    @Test
    fun theServersComeBackFromTheExport() {
        val json = SettingsBackup.toJson(mapOf("wifi_only" to true), keys, listOf(aServer()))

        val servers = SettingsBackup.serversFromJson(json, ids("new-1"), 5L)

        val s = servers.single()
        assertEquals("new-1", s.serverId)
        assertEquals("", s.password)
        assertEquals("alice", s.username)
        assertEquals("X-Trace: on", s.customHeaders)
        // The settings come back as before.
        assertEquals(mapOf("wifi_only" to true), SettingsBackup.fromJson(json, keys))
    }

    // What main's reader does with a file that has servers: it reads format, version and settings only.
    // This is its code as it is on main (0c9ea4f3), without the cover size step, which is not read here.
    private fun readerOnMain(json: String): Map<String, Any>? {
        val root = runCatching { com.google.gson.JsonParser.parseString(json).asJsonObject }.getOrNull() ?: return null
        val format = root.get("format")?.takeIf { it.isJsonPrimitive }?.asString
        if (format != "cithara-settings" && format != "tempus-settings") return null
        val version = runCatching {
            root.get("version")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }
                ?.asBigDecimal?.intValueExact()
        }.getOrNull()
        if (version != 1) return null
        val settings = root.get("settings")?.takeIf { it.isJsonObject }?.asJsonObject ?: return null
        val values = mutableMapOf<String, Any>()
        for ((key, element) in settings.entrySet()) {
            val spec = keys[key] ?: continue
            val primitive = element.takeIf { it.isJsonPrimitive }?.asJsonPrimitive ?: continue
            val value: Any = when (spec.type) {
                SettingsBackup.Type.BOOLEAN -> if (primitive.isBoolean) primitive.asBoolean else continue
                SettingsBackup.Type.INT -> if (primitive.isNumber) {
                    runCatching { primitive.asBigDecimal.intValueExact() }.getOrNull() ?: continue
                } else continue
                SettingsBackup.Type.STRING -> if (primitive.isString) primitive.asString else continue
            }
            if (spec.allows(value)) values[key] = value
        }
        return values
    }

    @Test
    fun anOlderCitharaStillReadsTheSettingsOfAFileWithServers() {
        val json = SettingsBackup.toJson(mapOf("wifi_only" to true, "theme" to "dark"), keys, listOf(aServer()))

        // The reader of main ignores the field it does not know ...
        assertEquals(mapOf("wifi_only" to true, "theme" to "dark"), readerOnMain(json))
        // ... and refuses a version it does not know, which is why the file is not version 2.
        assertNull(readerOnMain(json.replace("\"version\":1", "\"version\":2")))
        // The reader of this app reads it the same.
        assertEquals(readerOnMain(json), SettingsBackup.fromJson(json, keys))
    }

    @Test
    fun aVersion1FileWithoutServersImportsAsBeforeWithNoServers() {
        val json = settings(""""wifi_only":true""")
        assertEquals(mapOf("wifi_only" to true), SettingsBackup.fromJson(json, keys))
        assertTrue(SettingsBackup.serversFromJson(json, ids(), 0L).isEmpty())
    }

    @Test
    fun aPredecessorFormatFileImportsAsBeforeWithNoServers() {
        val json = """{"format":"tempus-settings","version":1,"settings":{"wifi_only":true},
            "servers":[{"address":"https://music.example.org","username":"alice"}]}"""
        assertEquals(mapOf("wifi_only" to true), SettingsBackup.fromJson(json, keys))
        assertTrue(SettingsBackup.serversFromJson(json, ids("x"), 0L).isEmpty())
    }

    @Test
    fun noServersComeFromAFileTheSettingsReaderRefuses() {
        val servers = """"servers":[{"address":"https://music.example.org","username":"alice"}]"""
        for (head in listOf(
            """"format":"cithara-settings","version":2,"settings":{}""",
            """"format":"other","version":1,"settings":{}""",
            """"format":"cithara-settings","version":1""",
        )) {
            assertTrue(head, SettingsBackup.serversFromJson("{$head,$servers}", ids("x"), 0L).isEmpty())
        }
        assertTrue(SettingsBackup.serversFromJson("not json", ids("x"), 0L).isEmpty())
    }

    @Test
    fun aMalformedServersEntryDoesNotSpoilTheSettings() {
        val json = """{"format":"cithara-settings","version":1,"settings":{"wifi_only":true},
            "servers":[7,{"address":"https://music.example.org"},{"address":"https://ok.example.org","username":"bob"}]}"""

        assertEquals(mapOf("wifi_only" to true), SettingsBackup.fromJson(json, keys))
        assertEquals(listOf("ok.example.org"), SettingsBackup.serversFromJson(json, ids("n1", "n2"), 0L).map { it.serverName })
        // A servers field that is not an array does not either.
        val broken = """{"format":"cithara-settings","version":1,"settings":{"wifi_only":true},"servers":"x"}"""
        assertEquals(mapOf("wifi_only" to true), SettingsBackup.fromJson(broken, keys))
        assertTrue(SettingsBackup.serversFromJson(broken, ids("x"), 0L).isEmpty())
    }

    @Test
    fun theSizeLimitStillHolds() {
        val limit = SettingsBackup.MAX_FILE_BYTES
        assertEquals(256 * 1024, limit)
        fun text(bytes: Int) = "a".repeat(bytes).byteInputStream()

        assertEquals(limit, SettingsBackup.readLimited(text(limit))!!.length)
        assertNull(SettingsBackup.readLimited(text(limit + 1)))
        assertNull(SettingsBackup.readLimited(text(limit * 2)))
        assertEquals("", SettingsBackup.readLimited(text(0)))
    }

    @Test
    fun aFileWithManyServersStaysUnderTheLimitAndIsRead() {
        // 500 servers with long names and headers are about 100 KB, well within the 256 KB the importer reads.
        val servers = (1..500).map { aServer(id = "id-$it", user = "user-$it", address = "https://host$it.example.org") }
        val json = SettingsBackup.toJson(mapOf("wifi_only" to true), keys, servers)

        val read = SettingsBackup.readLimited(json.byteInputStream())!!

        assertEquals(500, SettingsBackup.serversFromJson(read, { java.util.UUID.randomUUID().toString() }, 0L).size)
    }

    private fun parse(path: String): Element =
        DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
            .newDocumentBuilder().parse(File(res, path)).documentElement

    private fun Element.attr(name: String): String? =
        (0 until attributes.length).map { attributes.item(it) }
            .firstOrNull { (it.localName ?: it.nodeName) == name }?.nodeValue

    private fun Element.descendants(): List<Element> {
        val nodes = getElementsByTagName("*")
        return (0 until nodes.length).map { nodes.item(it) as Element }
    }

    private val arrays: Map<String, List<String>> by lazy {
        parse("values/arrays.xml").descendants().filter { it.tagName == "string-array" }.associate { array ->
            array.attr("name")!! to array.descendants().map { it.textContent.trim() }
        }
    }

    private fun declared(): List<Declared> = parse("xml/global_preferences.xml").descendants().mapNotNull { el ->
        val key = el.attr("key") ?: return@mapNotNull null
        Declared(
            tag = el.tagName,
            key = key,
            entryValues = el.attr("entryValues")?.removePrefix("@array/")?.let { arrays.getValue(it) },
            min = el.attr("min")?.toInt(),
            max = el.attr("max")?.toInt(),
        )
    }

    private fun realKeys(): Map<String, Spec> {
        val languages = parse("xml/locale_config.xml").descendants().map { it.attr("name")!! } + "default"
        return SettingsBackup.schema(declared(), arrays.getValue("theme_list_values"), languages)
    }
}
