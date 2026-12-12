package com.gesaracino.cithara.repository

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Room returns a new LiveData on every DAO call, so `dao.query().observeForever(o)` followed by
 * `dao.query().removeObserver(o)` removes from an object the observer was never added to: the
 * observer then stays attached for the life of the process and re-runs on every insert (BAT-09).
 * The Android Auto repositories read the history once, on a thread, with a one-shot DAO method.
 */
class NoLeakedObserversAuditTest {
    private val root: File = listOf(".", "app").map { File(it) }.first { File(it, "src/full/java").isDirectory }

    private val repositoryDir = File(root, "src/full/java/com/gesaracino/cithara/repository")
    private val guarded = listOf("AutomotiveRepository.java", "MadeForYouBuilder.java")

    @Test
    fun theGuardedFilesExist() {
        for (name in guarded) {
            assertTrue("$name not found under $repositoryDir", File(repositoryDir, name).isFile)
        }
    }

    @Test
    fun noObserveForeverInTheAndroidAutoRepositoryFilesOfTheHistory() {
        for (name in guarded) {
            val text = File(repositoryDir, name).readText()
            assertEquals("$name must not call observeForever(", 0, Regex("""\bobserveForever\s*\(""").findAll(text).count())
        }
    }

    @Test
    fun noObserveForeverOnADaoCallAnywhereInTheCitharaRepositories() {
        val daoCall = Regex("""(?:[Dd]ao\s*(?:\(\s*\))?)\s*\.\s*\w+\s*\([^;]*\)\s*\.\s*observeForever\s*\(""")
        val offenders = repositoryDir.walkTopDown()
            .filter { it.isFile && (it.extension == "java" || it.extension == "kt") }
            .filter { daoCall.containsMatchIn(it.readText()) }
            .map { it.name }
            .toList()
        assertEquals("observeForever on a DAO call in", emptyList<String>(), offenders)
    }
}
