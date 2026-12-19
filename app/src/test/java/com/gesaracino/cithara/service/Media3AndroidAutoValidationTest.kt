package com.gesaracino.cithara.service

import androidx.annotation.OptIn
import androidx.media3.common.MediaLibraryInfo
import androidx.media3.common.util.UnstableApi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.LocalDate
import java.util.Properties

/**
 * Tripwire: the Android Auto behaviour of this app relies on unstable Media3 behaviour (non-fatal session errors,
 * library error replication, the player-error wrapper). A Media3 upgrade, whether a catalogue bump or a change in
 * transitive resolution, must not land without the Android Auto revalidation recorded in
 * `src/test/resources/android-auto/media3-validation.properties`.
 */
@OptIn(UnstableApi::class)
class Media3AndroidAutoValidationTest {
    private val root: File = listOf(".", "app").map { File(it) }.first { File(it, "src/main/java").isDirectory }
    private val recordFile = File(root, "src/test/resources/android-auto/media3-validation.properties")
    private val record: Properties by lazy { Properties().apply { recordFile.reader().use { load(it) } } }

    private fun message(what: String, found: String, recorded: String) =
        "Media3 $what is $found but Android Auto was last validated with $recorded. Android Auto relies on unstable Media3 " +
            "behaviour: the revalidation in docs/architecture/ANDROID_AUTO_MESSAGES.md (\"Media3 upgrades\") must pass before " +
            "media3.version (and validated.on) are updated in app/src/test/resources/android-auto/media3-validation.properties."

    @Test
    fun runtimeMedia3VersionIsTheValidatedOne() {
        val recorded = record.getProperty("media3.version").orEmpty().trim()
        assertEquals(message("on the classpath", MediaLibraryInfo.VERSION, recorded), recorded, MediaLibraryInfo.VERSION)
    }

    @Test
    fun catalogueMedia3VersionIsTheValidatedOne() {
        val catalogue = File(root, "../gradle/libs.versions.toml")
        assertTrue("the version catalogue is found at ${catalogue.path}", catalogue.isFile)
        val declared = catalogue.readLines().map { it.trim() }
            .firstNotNullOfOrNull { Regex("""^media3\s*=\s*"([^"]+)"""").find(it)?.groupValues?.get(1) }
        val recorded = record.getProperty("media3.version").orEmpty().trim()
        assertEquals(message("in gradle/libs.versions.toml", declared ?: "missing", recorded), recorded, declared)
    }

    @Test
    fun theValidationRecordIsComplete() {
        assertTrue("the record exists at ${recordFile.path}", recordFile.isFile)
        for (key in listOf("media3.version", "androidAuto.version", "validated.on")) {
            assertTrue("$key is set in the record", !record.getProperty(key).isNullOrBlank())
        }
        LocalDate.parse(record.getProperty("validated.on").trim()) // ISO date, throws otherwise
    }
}
