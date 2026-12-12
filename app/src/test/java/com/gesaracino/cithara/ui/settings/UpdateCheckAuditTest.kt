package com.gesaracino.cithara.ui.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The app does not check for updates, on GitHub or in any store: it has no client for GitHub's
 * releases API, no update dialog and no setting for it. The "Github" and "User support" rows of
 * Settings are plain links and stay. The Play billing screen may open the app's store listing to
 * manage its one-time purchase, but it does not call a store update API. A source that brings an
 * update check back fails here.
 */
class UpdateCheckAuditTest {
    private val root: File = listOf(".", "app").map { File(it) }.first { File(it, "src/main/java").isDirectory }

    private val codeDirs = listOf("src/main/java", "src/full/java", "src/libre/java", "src/play/java")
    private val resDirs = listOf("src/main/res", "src/full/res", "src/libre/res", "src/play/res")
    private val manifests = listOf("src/main", "src/full", "src/libre", "src/play").map { "$it/AndroidManifest.xml" }

    private fun filesIn(dirs: List<String>, extensions: Set<String>): List<File> =
        dirs.map { File(root, it) }
            .filter { it.isDirectory }
            .flatMap { dir -> dir.walkTopDown().filter { it.isFile && it.extension in extensions }.toList() }

    private fun code() = filesIn(codeDirs, setOf("java", "kt"))
    private fun resources() = filesIn(resDirs, setOf("xml"))
    private fun manifestFiles() = manifests.map { File(root, it) }.filter { it.isFile }

    /** What only an update check mentions: the releases API, a store's update API, the update dialog. */
    private val forbiddenInCode = listOf(
        "api.github.com",
        "releases/latest",
        "/releases\"",
        "LatestRelease",
        "ReleaseClient",
        "ReleaseService",
        "GithubTempoUpdateDialog",
        "getGithubClientInstance",
        "isGithubUpdateEnabled",
        "github_update",
        "next_update_check",
        "AppUpdateManager",
        "com.google.android.play.core",
        "com.google.android.play.core.appupdate",
    )

    @Test
    fun noCodeReferencesGitHubsReleasesApiOrAnUpdateDialog() {
        val sources = code()
        assertTrue("no sources found", sources.isNotEmpty())
        val hits = sources.flatMap { file ->
            val text = file.readText()
            forbiddenInCode.filter { it in text }.map { "${file.relativeTo(root).path}: $it" }
        }
        assertEquals(emptyList<String>(), hits)
    }

    @Test
    fun onlyThePlayPurchaseCodeOpensTheStoreListing() {
        // The call lives in the shared PlayBillingSupport, used by the purchase delegate and launcher.
        val storeLinks = code().filter { file ->
            val text = file.readText()
            "market://" in text || "play.google.com/store" in text
        }.map { it.relativeTo(root).path }
        assertEquals(
            listOf("src/play/java/com/gesaracino/cithara/ui/purchase/PlayBillingSupport.kt"),
            storeLinks,
        )
    }

    @Test
    fun theGitHubClientPackageIsGone() {
        assertFalse(File(root, "src/main/java/com/gesaracino/cithara/github").exists())
        assertFalse(File(root, "src/main/java/com/gesaracino/cithara/ui/dialog/GithubTempoUpdateDialog.java").exists())
        assertFalse(File(root, "src/main/res/layout/dialog_github_tempo_update.xml").exists())
    }

    @Test
    fun noResourceOrManifestHasAnUpdateCheck() {
        val hits = (resources() + manifestFiles()).flatMap { file ->
            val text = file.readText()
            listOf("github_update", "github_tempo_update", "market://", "play.google.com/store")
                .filter { it in text }.map { "${file.relativeTo(root).path}: $it" }
        }
        assertEquals(emptyList<String>(), hits)
    }

    @Test
    fun theSettingsXmlHasNoUpdateCategory() {
        val text = File(root, "src/main/res/xml/global_preferences.xml").readText()
        assertFalse(text.contains("settings_github_update_category_key"))
        assertFalse(text.contains("github_update_check"))
        assertFalse(text.contains("update", ignoreCase = true))
    }

    @Test
    fun noBuildDependsOnAStoreUpdateLibrary() {
        val builds = listOf("build.gradle", "../gradle/libs.versions.toml", "../build.gradle")
            .map { File(root, it) }.filter { it.isFile }
        assertTrue(builds.isNotEmpty())
        for (file in builds) {
            val text = file.readText()
            for (needle in listOf("play-core", "play.core", "app-update", "appupdate")) {
                assertFalse("${file.name} mentions $needle", needle in text)
            }
        }
    }

    @Test
    fun theRepositoryLinkOfTheAboutPageStays() {
        val prefs = File(root, "src/main/res/xml/global_preferences.xml").readText()
        assertTrue("@string/settings_github_link" in prefs)
        val strings = File(root, "src/main/res/values/strings.xml").readText()
        assertTrue("https://github.com/tetherless-labs/cithara</string>" in strings)
    }
}
