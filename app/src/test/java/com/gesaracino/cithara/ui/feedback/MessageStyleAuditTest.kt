package com.gesaracino.cithara.ui.feedback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Every message bar of the app looks and lasts the same: a Material snackbar is made only by
 * [ActionFeedback] (which also sends it inside a sheet or the open Up next), and a Compose message
 * area draws its bars with [AppSnackbar]. Toasts have their own audit, [ToastAuditTest].
 */
class MessageStyleAuditTest {
    private val root: File = listOf(".", "app").map { File(it) }.first { File(it, "src/main/java").isDirectory }
    private val base = File(root, "src/main/java/com/gesaracino/cithara")

    private fun sources(): List<File> =
        File(root, "src/main/java").walkTopDown().filter { it.isFile && (it.extension == "java" || it.extension == "kt") }.toList()

    private fun File.path(): String = relativeTo(base).invariantSeparatorsPath

    @Test
    fun onlyActionFeedbackMakesAMaterialSnackbar() {
        val makers = sources().filter { "Snackbar.make(" in it.readText() }.map { it.path() }.sorted()

        assertEquals(listOf("ui/feedback/ActionFeedback.java"), makers)
    }

    @Test
    fun everyComposeMessageAreaDrawsTheAppsBar() {
        val hosts = sources().filter { file ->
            file.extension == "kt" && file.readLines().any { it.trim().startsWith("SnackbarHost(") }
        }
        assertTrue("the Up next sheet has one, so the check still finds it", hosts.isNotEmpty())

        hosts.forEach { file ->
            assertTrue("${file.path()} shows Compose's default bar instead of AppSnackbar", "AppSnackbar(" in file.readText())
        }
    }
}
