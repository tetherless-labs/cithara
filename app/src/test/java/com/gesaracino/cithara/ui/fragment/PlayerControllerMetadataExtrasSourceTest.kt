package com.gesaracino.cithara.ui.fragment

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * `MediaMetadata.extras` is `@Nullable` (Media3). With Media3 1.11.1, a Cast player reports tracks before its
 * metadata carries the app's extras, so a tracks change met a null extras bundle and crashed on the switch to
 * Cast. The player screen must never dereference a controller's metadata extras without a null check.
 */
class PlayerControllerMetadataExtrasSourceTest {
    private val root: File = listOf(".", "app").map { File(it) }.first { File(it, "src/main/java").isDirectory }
    private val java = File(root, "src/main/java/com/gesaracino/cithara/ui/fragment")

    @Test
    fun thePlayerScreenNeverDereferencesMetadataExtrasWithoutANullCheck() {
        val lines = File(java, "PlayerControllerFragment.java").readLines()
        val dereference = Regex("""getMediaMetadata\(\)\.extras\.(get|contains)""")
        // A dereference is guarded when the line just before it tests the same bundle against null.
        val unguarded = lines.withIndex()
            .filter { (i, line) -> dereference.containsMatchIn(line) && !(i > 0 && lines[i - 1].contains("extras != null")) }
            .map { (i, line) -> "line ${i + 1}: ${line.trim()}" }
        assertTrue("Unguarded MediaMetadata.extras dereference: $unguarded", unguarded.isEmpty())
    }
}
