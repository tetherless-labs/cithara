package com.gesaracino.cithara.testutil.subsonic

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * TEST-014: requirement traceability. Scans the compiled test classes for `@Test` methods that carry
 * [SpecRequirement] (on the method or on the class), checks that every id is in the catalogue
 * (`subsonic/requirements.txt`) and writes `build/reports/spec-traceability.md` of the module.
 *
 * The report lists every catalogue id with the tests that cover it, or `none`. This test never fails
 * on a gap: REL-004 checks the report. It fails on an unknown id, which catches typos.
 */
class SpecTraceabilityReportTest {

    @Test
    @SpecRequirement("APP-TRACE-001")
    fun writesTheReportAndEveryAnnotatedIdIsInTheCatalogue() {
        val catalogue = SpecTraceability.loadCatalogue()
        val classes = SpecTraceability.loadTestClasses(SpecTraceability.testClassDirectories())
        assertTrue("no test class found on the classpath", classes.isNotEmpty())
        val tests = SpecTraceability.annotatedTests(classes, skipOwnSamples = true)

        val report = SpecTraceability.render(catalogue, tests)
        val file = SpecTraceability.reportFile()
        file.parentFile?.mkdirs()
        file.writeText(report)

        val unknown = SpecTraceability.unknownIds(catalogue, tests)
        assertTrue(
            "ids not in requirements.txt (typo?): $unknown",
            unknown.isEmpty(),
        )
        // The scan found this very test, so the class directory and the annotation reading work.
        val own = name(SpecTraceabilityReportTest::class.java, "writesTheReportAndEveryAnnotatedIdIsInTheCatalogue")
        assertTrue(
            "this test is not in the report of APP-TRACE-001",
            own in SpecTraceability.coverage(catalogue, tests).getValue("APP-TRACE-001"),
        )
        assertTrue(file.readText().contains("| APP-TRACE-001 |"))
    }

    @Test
    fun theCatalogueHasSixtySixDistinctWellFormedIds() {
        val catalogue = SpecTraceability.loadCatalogue()
        assertEquals(66, catalogue.size)
        assertEquals(66, catalogue.map { it.id }.toSet().size)
        val shape = Regex("(SUB|OS|APP)-[A-Z]+-[0-9]{3}")
        for (requirement in catalogue) {
            assertTrue("bad id ${requirement.id}", shape.matches(requirement.id))
            assertTrue("no title for ${requirement.id}", requirement.title.isNotBlank())
        }
    }

    @Test
    @SpecRequirement("APP-TRACE-001")
    fun aMethodAnnotationAndAClassAnnotationBothReachTheReport() {
        val catalogue = SpecTraceability.loadCatalogue()
        val tests = SpecTraceability.annotatedTests(listOf(ClassLevelSample::class.java, MethodLevelSample::class.java))

        // Class level: every @Test of the class; the helper that is not a test is ignored.
        assertEquals(
            listOf(name(ClassLevelSample::class.java, "first"), name(ClassLevelSample::class.java, "second")),
            SpecTraceability.coverage(catalogue, tests).getValue("SUB-AUTH-001"),
        )
        // Method level, with the class ids added; a test without any annotation does not appear.
        assertEquals(
            listOf(
                name(ClassLevelSample::class.java, "first"),
                name(ClassLevelSample::class.java, "second"),
                name(MethodLevelSample::class.java, "annotatedTest"),
            ),
            SpecTraceability.coverage(catalogue, tests).getValue("SUB-REQ-001"),
        )
        assertEquals(
            listOf(name(MethodLevelSample::class.java, "annotatedTest")),
            SpecTraceability.coverage(catalogue, tests).getValue("OS-EXT-001"),
        )
        assertEquals(emptyList<String>(), SpecTraceability.coverage(catalogue, tests).getValue("OS-LYRICS-002"))
        assertFalse(tests.any { it.name.endsWith("plainTest") })

        val report = SpecTraceability.render(catalogue, tests)
        val row = report.lines().single { it.startsWith("| OS-EXT-001 |") }
        assertTrue(row, row.contains(name(MethodLevelSample::class.java, "annotatedTest")))
        assertTrue(report.lines().single { it.startsWith("| OS-LYRICS-002 |") }.endsWith("| 0 | none |"))
        assertTrue(report, report.contains("Catalogue requirements: 66"))
        assertTrue(report, report.contains("Requirements with a test: 3"))
        assertTrue(report, report.contains("Requirements without a test: 63"))
        assertTrue(report, report.contains("Annotated tests: 3"))
    }

    @Test
    @SpecRequirement("APP-TRACE-001")
    fun anIdOutsideTheCatalogueIsReportedAsUnknown() {
        val catalogue = SpecTraceability.loadCatalogue()
        val tests = SpecTraceability.annotatedTests(listOf(TypoSample::class.java))

        assertEquals(
            listOf("SUB-AUTH-0001", "SUB-NOPE-001"),
            SpecTraceability.unknownIds(catalogue, tests).map { it.id },
        )
        val report = SpecTraceability.render(catalogue, tests)
        assertTrue(report, report.contains("Unknown ids: 2"))
        assertTrue(report, report.contains("SUB-NOPE-001"))
    }

    private fun name(cls: Class<*>, method: String) = SpecTraceability.displayName(cls, method)

    // The samples below are scanned by the tests above only. The real scan skips classes nested in
    // this one, so they never count as coverage.

    @SpecRequirement("SUB-AUTH-001", "SUB-REQ-001")
    class ClassLevelSample {
        @Test
        fun first() = Unit

        @Test
        fun second() = Unit

        @Suppress("unused")
        fun helper() = Unit
    }

    class MethodLevelSample {
        @Test
        @SpecRequirement("SUB-REQ-001", "OS-EXT-001")
        fun annotatedTest() = Unit

        @Test
        fun plainTest() = Unit

        @Suppress("unused")
        @SpecRequirement("OS-LYRICS-002")
        fun annotatedHelperThatIsNotATest() = Unit
    }

    class TypoSample {
        @Test
        @SpecRequirement("SUB-NOPE-001", "SUB-AUTH-0001", "SUB-AUTH-001")
        fun typo() = Unit
    }
}

/** One line of `requirements.txt`. */
internal data class Requirement(val id: String, val title: String)

/** A `@Test` method with the ids of its annotation and of its class's. */
internal data class AnnotatedTest(val name: String, val ids: List<String>)

/** An annotated test naming an id that is not in the catalogue. */
internal data class UnknownId(val id: String, val test: String)

internal object SpecTraceability {
    private const val CATALOGUE_RESOURCE = "subsonic/requirements.txt"
    private const val PACKAGE_PREFIX = "com.gesaracino.cithara."
    private val OWN_CLASS = SpecTraceabilityReportTest::class.java.name

    /** `requirements.txt`: `id`, a tab, the short title; in catalogue order. */
    fun loadCatalogue(): List<Requirement> {
        val stream = SpecTraceability::class.java.classLoader?.getResourceAsStream(CATALOGUE_RESOURCE)
            ?: error("$CATALOGUE_RESOURCE is not on the test classpath")
        return stream.bufferedReader(Charsets.UTF_8).useLines { lines ->
            lines.filter { it.isNotBlank() }.map { line ->
                val parts = line.split('\t', limit = 2)
                require(parts.size == 2) { "no tab in requirements.txt line: $line" }
                Requirement(parts[0].trim(), parts[1].trim())
            }.toList()
        }
    }

    private fun codeSourceDirectory(): File? =
        runCatching { File(SpecTraceabilityReportTest::class.java.protectionDomain?.codeSource?.location?.toURI()!!) }
            .getOrNull()
            ?.takeIf { it.isDirectory }

    /**
     * The directories holding the compiled tests: the one this class was loaded from, plus every
     * directory of the class path that belongs to a unit-test variant (Gradle splits the Java and
     * the Kotlin output of the test source set into two directories).
     */
    fun testClassDirectories(): List<File> {
        val found = linkedSetOf<File>()
        codeSourceDirectory()?.let { found += it }
        System.getProperty("java.class.path").orEmpty()
            .split(File.pathSeparatorChar)
            .filter { it.isNotBlank() }
            .map { File(it) }
            .filter { it.isDirectory && it.path.contains("unittest", ignoreCase = true) }
            .forEach { found += it }
        return found.toList()
    }

    /** Loads (without initialising) every class under [directories]; a class that cannot link is skipped. */
    fun loadTestClasses(directories: List<File>): List<Class<*>> {
        val loader = SpecTraceability::class.java.classLoader
        val classes = linkedMapOf<String, Class<*>>()
        for (directory in directories) {
            directory.walkTopDown()
                .filter { it.isFile && it.extension == "class" }
                .map { it.relativeTo(directory).path.removeSuffix(".class").replace(File.separatorChar, '.') }
                .filter { !it.endsWith("module-info") && !it.endsWith("package-info") }
                .forEach { name ->
                    if (name !in classes) {
                        try {
                            classes[name] = Class.forName(name, false, loader)
                        } catch (_: Throwable) {
                            // NoClassDefFoundError and friends: not a class the scan can read.
                        }
                    }
                }
        }
        return classes.values.toList()
    }

    /**
     * Every `@Test` method that has an id, by its own annotation or its class's. Classes nested in
     * [SpecTraceabilityReportTest] (the samples of its tests) are not scanned by the real run.
     */
    fun annotatedTests(classes: List<Class<*>>, skipOwnSamples: Boolean = false): List<AnnotatedTest> {
        val tests = mutableListOf<AnnotatedTest>()
        for (cls in classes) {
            if (skipOwnSamples && cls.name.startsWith("$OWN_CLASS$")) continue
            val methods = try {
                cls.declaredMethods
            } catch (_: Throwable) {
                continue
            }
            val classIds = cls.getAnnotation(SpecRequirement::class.java)?.ids.orEmpty()
            for (method in methods.sortedBy { it.name }) {
                if (!method.isAnnotationPresent(org.junit.Test::class.java)) continue
                val ids = (classIds.asList() + method.getAnnotation(SpecRequirement::class.java)?.ids.orEmpty()).distinct()
                if (ids.isNotEmpty()) tests += AnnotatedTest(displayName(cls, method.name), ids)
            }
        }
        return tests
    }

    /** `testutil.subsonic.Class.method`: the class name without the common package prefix. */
    fun displayName(cls: Class<*>, method: String): String =
        "${cls.name.removePrefix(PACKAGE_PREFIX)}.$method"

    /** For each catalogue id, the sorted names of the tests that cover it. */
    fun coverage(catalogue: List<Requirement>, tests: List<AnnotatedTest>): Map<String, List<String>> =
        catalogue.associate { requirement ->
            requirement.id to tests.filter { requirement.id in it.ids }.map { it.name }.distinct().sorted()
        }

    fun unknownIds(catalogue: List<Requirement>, tests: List<AnnotatedTest>): List<UnknownId> {
        val known = catalogue.map { it.id }.toSet()
        return tests.flatMap { test -> test.ids.filter { it !in known }.map { UnknownId(it, test.name) } }
            .sortedWith(compareBy({ it.id }, { it.test }))
    }

    /**
     * The report. One table row per catalogue id: `| id | title | count | tests or none |`. The
     * samples of this class's own tests are not scanned in the real run (see [annotatedTests]).
     */
    fun render(catalogue: List<Requirement>, tests: List<AnnotatedTest>): String {
        val covered = coverage(catalogue, tests)
        val unknown = unknownIds(catalogue, tests)
        val withTests = covered.values.count { it.isNotEmpty() }
        return buildString {
            appendLine("# Specification traceability")
            appendLine()
            appendLine("Generated by `SpecTraceabilityReportTest` from the `@SpecRequirement` annotations of the unit tests.")
            appendLine("Do not edit. The catalogue is `app/src/test/resources/subsonic/requirements.txt`.")
            appendLine()
            appendLine("## Totals")
            appendLine()
            appendLine("- Catalogue requirements: ${catalogue.size}")
            appendLine("- Requirements with a test: $withTests")
            appendLine("- Requirements without a test: ${catalogue.size - withTests}")
            appendLine("- Annotated tests: ${tests.size}")
            appendLine("- Unknown ids: ${unknown.size}")
            appendLine()
            appendLine("## Requirements")
            appendLine()
            appendLine("| Id | Requirement | Tests | Covering tests |")
            appendLine("|---|---|---|---|")
            for (requirement in catalogue) {
                val names = covered.getValue(requirement.id)
                val cell = if (names.isEmpty()) "none" else names.joinToString(", ") { "`$it`" }
                appendLine("| ${requirement.id} | ${escapeCell(requirement.title)} | ${names.size} | $cell |")
            }
            appendLine()
            appendLine("## Unknown ids")
            appendLine()
            if (unknown.isEmpty()) {
                appendLine("none")
            } else {
                for (entry in unknown) appendLine("- ${entry.id}: `${entry.test}`")
            }
        }
    }

    private fun escapeCell(text: String): String = text.replace("|", "\\|")

    /**
     * `build/reports/spec-traceability.md` of the module: the `build` directory above the compiled
     * test classes, else `build` under the working directory (the module directory under Gradle).
     */
    fun reportFile(): File {
        val build = generateSequence(codeSourceDirectory()) { it.parentFile }.firstOrNull { it.name == "build" }
            ?: File(System.getProperty("user.dir"), "build")
        return File(build, "reports/spec-traceability.md")
    }
}
