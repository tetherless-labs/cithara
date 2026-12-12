package com.gesaracino.cithara.viewmodel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The view model of the radio editor does not touch the wire (APP-ARCH-001, ARCH-008): the calls to the
 * server are [com.gesaracino.cithara.repository.RadioRepository]'s, which hands over a result the view
 * model turns into a message. Checked in the sources.
 */
class RadioEditorViewModelBoundaryTest {
    private val root: File = listOf(".", "app").map { File(it) }.first { File(it, "src/main/java").isDirectory }

    private val viewModel = File(root, "src/main/java/com/gesaracino/cithara/viewmodel/RadioEditorViewModel.java").readText()

    private val imports: List<String> = viewModel.lines().map { it.trim() }.filter { it.startsWith("import ") }

    @Test
    fun theViewModelImportsNoWireType() {
        assertTrue("imports found", imports.isNotEmpty())
        val wire = imports.filter {
            it.startsWith("import retrofit2.") ||
                it.contains(".ApiResponse;") ||
                it.contains(".SubsonicResponse;") ||
                it.startsWith("import com.gesaracino.cithara.subsonic.base.")
        }
        assertEquals("wire imports", emptyList<String>(), wire)
    }

    @Test
    fun theViewModelNamesNoWireTypeInItsCode() {
        val code = viewModel.lines().filterNot { it.trim().startsWith("import ") }.joinToString("\n")
        for (name in listOf("retrofit2", "ApiResponse", "SubsonicResponse", "Callback<", "Response<", "Call<", ".enqueue(")) {
            assertFalse("the code mentions $name", code.contains(name))
        }
    }

    @Test
    fun theCallsToTheServerAreTheRepositorys() {
        for (call in listOf("createInternetRadioStation(", "updateInternetRadioStation(", "deleteInternetRadioStation(")) {
            assertTrue("the view model calls $call", viewModel.contains("radioRepository.$call"))
        }
    }
}
