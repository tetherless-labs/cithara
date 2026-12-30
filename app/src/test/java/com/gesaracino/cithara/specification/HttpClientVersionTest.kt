package com.gesaracino.cithara.specification

import androidx.media3.common.MediaLibraryInfo
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.AssumptionViolatedException
import org.junit.Test
import java.io.File
import java.time.Clock
import java.util.Properties
import java.util.jar.JarFile

/**
 * Tripwire of the HTTP client (specification BS-008-005): the app relies on behaviour of its HTTP client, part of it
 * only observed, and its version can change through another library without anyone choosing it. The policy is
 * [HttpClientVersionRules]; the record is `src/test/resources/http-client/http-client-validation.properties`.
 *
 * Where the version on the classpath comes from: OkHttp from `okhttp3.OkHttp.VERSION`; the Media3 data source from
 * `MediaLibraryInfo.VERSION`, which all Media3 modules share; okio from the `Bundle-Version` of its jar's manifest;
 * Retrofit publishes its version in neither, so it is read from the jar's file name (`retrofit-<version>.jar`, the
 * layout of the Maven repository). A version that cannot be read fails the test.
 *
 * Gradle reuses the result of an unchanged test task, so this test alone would see the end of a pending period only when
 * the tests run again; `tools/ci/spec_baseline.py` reads the record on every run and blocks then.
 *
 * A pass on the first record means: no change since the first record; not revalidated.
 */
class HttpClientVersionTest {
    private val root: File = listOf(".", "app").map { File(it) }.first { File(it, "src/main/java").isDirectory }

    private fun jarOf(className: String): File =
        File(checkNotNull(Class.forName(className).protectionDomain?.codeSource?.location) { "$className has no jar" }.toURI())

    private fun usedVersions(): Map<String, String> {
        val retrofit = jarOf("retrofit2.Retrofit")
        val okio = jarOf("okio.ByteString")
        return mapOf(
            "okhttp" to Class.forName("okhttp3.OkHttp").getField("VERSION").get(null) as String,
            "retrofit" to checkNotNull(Regex("""retrofit-(\d.*)\.jar$""").find(retrofit.name)) {
                "the version of Retrofit cannot be read from ${retrofit.name}"
            }.groupValues[1],
            // Read by reflection: the constant would otherwise be copied into this class at compile time.
            "media3-datasource-okhttp" to MediaLibraryInfo::class.java.getField("VERSION").get(null) as String,
            "okio" to checkNotNull(JarFile(okio).use { it.manifest?.mainAttributes?.getValue("Bundle-Version") }) {
                "the version of okio cannot be read from ${okio.name}"
            },
        )
    }

    private fun declaredVersions(): Map<String, String> {
        val catalogue = File(root, "../gradle/libs.versions.toml")
        assertTrue("the version catalogue is found at ${catalogue.path}", catalogue.isFile)
        val lines = catalogue.readLines().map { it.trim() }
        return HttpClientVersionRules.DECLARATIONS.mapValues { (_, key) ->
            val declaration = Regex("""^${Regex.escape(key)}\s*=\s*"([^"]+)"""")
            lines.firstNotNullOfOrNull { declaration.find(it)?.groupValues?.get(1) } ?: "missing"
        }
    }

    @Test
    fun theHttpClientIsTheRecordedOne_orItsRevalidationIsPending() {
        val recordFile = File(root, "src/test/resources/http-client/http-client-validation.properties")
        val record = Properties().apply { recordFile.reader().use { load(it) } }
        val outcome = HttpClientVersionRules.check(
            usedVersions(),
            declaredVersions(),
            record,
            Clock.systemDefaultZone(),
            exists = { File(root, "../$it").isFile },
        )
        when (outcome) {
            HttpClientVersionOutcome.RecordedVersions ->
                if (HttpClientVersionRules.FIRST_REFERENCE.all { (library, version) ->
                        record.getProperty("reference.$library")?.trim() == version
                    }
                ) {
                    println("BS-008-005: no change since the first record; not revalidated")
                }
            is HttpClientVersionOutcome.RevalidationPending -> throw AssumptionViolatedException(outcome.message)
            is HttpClientVersionOutcome.UndeclaredChange -> fail(outcome.message)
            is HttpClientVersionOutcome.Overdue -> fail(outcome.message)
            is HttpClientVersionOutcome.InvalidRecord -> fail(outcome.message)
        }
    }
}
