package com.gesaracino.cithara.repository

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Internet radio decides what a server supports only through the radio capability evaluator. The record of the
 * other features ([com.gesaracino.cithara.subsonic.profile.Capabilities]) must not appear in any radio source again:
 * it reads an ambiguous answer as "not supported" for days.
 */
class RadioUsesOperationCapabilitiesSourceTest {
    private val root: File = listOf(".", "app").map { File(it) }.first { File(it, "src/main/java").isDirectory }
    private val base = File(root, "src/main/java/com/gesaracino/cithara")

    private fun radioSources(): List<File> =
        File(base, "library/radio").listFiles().orEmpty().toList() +
            File(base, "repository/RadioRepository.java") +
            File(base, "viewmodel").listFiles { f -> f.name.startsWith("Radio") }.orEmpty().toList()

    @Test
    fun noRadioSourceUsesTheOldCapabilities() {
        val sources = radioSources()
        assertTrue("the radio sources were found", sources.size >= 6 && sources.all { it.isFile })
        val old = Regex("""(?<![A-Za-z])Capabilities\b|\bshouldCall\b|profile\.Capabilities""")
        for (file in sources) {
            val hits = file.readLines().withIndex().filter { old.containsMatchIn(it.value) }
            assertTrue("${file.name} uses the old Capabilities: ${hits.map { it.index + 1 }}", hits.isEmpty())
        }
    }

    @Test
    fun theCarNeverPassesTheRadioListToTheOldCapabilities() {
        val car = File(root, "src/full/java/com/gesaracino/cithara/repository/AutomotiveRepository.java")
        assertTrue("the car repository was found", car.isFile)
        val hits = car.readLines().withIndex().filter {
            // shouldCall( and record( of this class are the old Capabilities' wrappers: the radio list must not reach them.
            Regex("""(?<![.\w])(shouldCall|record)\(\s*OP_GET_INTERNET_RADIO_STATIONS\b""").containsMatchIn(it.value)
        }
        assertTrue("the car asks the old Capabilities about the radio list: ${hits.map { it.index + 1 }}", hits.isEmpty())
    }
}
