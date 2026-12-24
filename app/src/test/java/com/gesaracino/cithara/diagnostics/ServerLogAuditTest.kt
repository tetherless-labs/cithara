package com.gesaracino.cithara.diagnostics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The server log is wired where the app talks to the server, is deleted where it was promised, and
 * stays off unless the user turns it on. Checked in the sources.
 */
class ServerLogAuditTest {
    private val root: File = listOf(".", "app").map { File(it) }.first { File(it, "src/main/java").isDirectory }

    private fun source(path: String) = File(root, "src/main/java/com/gesaracino/cithara/$path").readText()

    // A function that is not found fails the test instead of leaving the whole file to search.
    private fun body(path: String, signature: String): String {
        val source = source(path)
        assertTrue("$signature is in $path", source.contains(signature))
        return source.substringAfter(signature).substringBefore("\n    }")
            .lines().filterNot { it.trim().startsWith("//") }.joinToString("\n")
    }

    private fun res(path: String) = File(root, "src/main/$path").readText()

    @Test
    fun everyWayToTheServerIsRecorded() {
        assertTrue("library requests", source("subsonic/RetrofitClient.kt").contains(".addInterceptor(ServerLogInterceptor())"))
        assertTrue("covers", source("glide/IPv6StringLoader.java").contains(".addInterceptor(new ServerLogInterceptor())"))
        // MEDIA-003: the media answer guard sits above the log, so the log sees every answer before
        // the guard does.
        assertTrue(
            "streaming and Media3 downloads (the media guard above the log)",
            source("util/DownloadUtil.java").contains("httpDataSourceFactory = new MediaResponseGuard.Factory(new ServerLogDataSource.Factory(headersFactory));"),
        )
        val folder = source("util/ExternalAudioWriter.java")
        assertTrue("folder downloads: error status", folder.contains("ServerLog.recordHttpStatus("))
        assertTrue("folder downloads: no answer, only before the server answered", folder.contains("if (remoteSource && !serverAnswered)"))
    }

    @Test
    fun theLogIsDeletedWhenTurnedOffAndAtSignOut() {
        val turnOff = body("ui/settings/ServerLogSettings.kt", "private fun turnOff(")
        assertTrue(turnOff.contains("switch.isChecked = false") && turnOff.contains("ServerLog.clear()"))

        assertTrue(body("ui/activity/MainActivity.java", "public void quit()").contains("SignedInSession.end(this);"))
        assertTrue(body("ui/server/SignedInSession.kt", "fun end(context: Context)").contains("ServerLog.clear()"))
    }

    @Test
    fun itIsOffByDefaultAndABackupDoesNotTurnItOn() {
        val prefs = res("res/xml/global_preferences.xml")
        val switch = prefs.substringAfter("android:key=\"server_log_enabled\"").substringBefore("/>")
        val before = prefs.substringBefore("android:key=\"server_log_enabled\"").substringAfterLast("<SwitchPreference")
        assertTrue((before + switch).contains("android:defaultValue=\"false\""))
        assertTrue(source("util/Preferences.kt").contains("getBoolean(SERVER_LOG_ENABLED, false)"))
        assertTrue(source("util/SettingsBackup.kt").substringAfter("DEVICE_SPECIFIC = setOf(").substringBefore(")").contains("Preferences.SERVER_LOG_ENABLED"))
    }

    @Test
    fun nothingIsRecordedWhileItIsOff() {
        val log = source("diagnostics/ServerLog.kt")
        for (fn in listOf("override fun record(", "fun recordHttpStatus(", "fun recordFailure(", "fun onAppStart(")) {
            val body = log.substringAfter(fn).substringBefore("\n    }")
            assertTrue("$fn checks the switch first", body.lines().drop(1).first { it.isNotBlank() }.trim() == "if (!isRecording()) return")
        }
        assertTrue(source("diagnostics/ServerLogInterceptor.kt").contains("if (!sink.isRecording()) return chain.proceed(request)"))
        assertTrue(source("diagnostics/ServerLogDataSource.kt").contains("if (!sink.isRecording()) return upstream.open(dataSpec)"))
    }

    @Test
    fun theFileProviderSharesOnlyTheExportedLog() {
        val manifest = res("AndroidManifest.xml")
        assertTrue(manifest.contains("android:authorities=\"\${applicationId}.fileprovider\""))
        val paths = res("res/xml/file_paths.xml")
        assertEquals(1, Regex("<(cache|files|external)[a-z-]*path\\b").findAll(paths).count())
        assertTrue(paths.contains("path=\"server_log/\""))
        assertTrue(source("diagnostics/ServerLog.kt").contains("private const val EXPORT_DIR = \"server_log\""))
    }
}
