package com.gesaracino.cithara.ui

import com.gesaracino.cithara.ui.components.CitharaTextSizes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The app has five text sizes, all in sp so they follow the user's text size, and nothing smaller
 * than 12 sp: 28 Headline, 22 Title, 16 Body, 14 Secondary, 12 Label (res/values/typography.xml).
 *
 * This reads the sources the way ItalianCompletenessTest does and fails on any other size: a
 * textSize in a layout or style, a size in dp or sdp (which ignores the user's text size), a
 * size set from code (setTextSize, Compose fontSize) or a Compose style outside the five.
 *
 * The one exception is the fast scroller's 48 sp letter bubble, which has a comment of its own.
 */
class TextSizeScaleTest {

    private val allowed = setOf(12, 14, 16, 22, 28)

    /** file name -> the single size it may use outside the scale. */
    private val exceptions = mapOf("layout_fast_scrollbar.xml" to 48)

    private val resDir: File = listOf("src/main/res", "app/src/main/res")
        .map { File(it) }.first { it.isDirectory }

    private val srcDir: File = listOf("src", "app/src")
        .map { File(it) }.first { File(it, "main").isDirectory }

    /** Every resource XML of the shipped source sets (main and the flavors). */
    private fun xmlFiles(): List<File> =
        srcDir.listFiles { f -> File(f, "res").isDirectory && !f.name.startsWith("test") &&
            !f.name.startsWith("androidTest") && !f.name.startsWith("sharedTest") }!!
            .flatMap { File(it, "res").walkTopDown().toList() }
            .filter { it.isFile && it.extension == "xml" }

    /** Java and Kotlin of every source set that ships in the app (main and the flavors), not the tests. */
    private fun codeFiles(): List<File> =
        srcDir.listFiles { f -> f.isDirectory && !f.name.startsWith("test") && !f.name.startsWith("androidTest") &&
            !f.name.startsWith("sharedTest") }!!
            .flatMap { it.walkTopDown().toList() }
            .filter { it.isFile && (it.extension == "java" || it.extension == "kt") }

    private val xmlComment = Regex("<!--.*?-->", RegexOption.DOT_MATCHES_ALL)
    private val textSizeAttribute = Regex("""\btextSize\s*=\s*"([^"]*)"""")
    private val textSizeItem = Regex("""<item\s+name="(?:android:)?textSize"\s*>([^<]*)</item>""")
    private val spValue = Regex("""(\d+(?:\.\d+)?)sp""")

    /** What is wrong with each textSize of an XML file's text, as "value: reason". */
    private fun xmlProblems(text: String, exception: Int? = null): List<String> {
        val body = xmlComment.replace(text, "")
        val values = (textSizeAttribute.findAll(body) + textSizeItem.findAll(body)).map { it.groupValues[1].trim() }
        return values.mapNotNull { value ->
            val sp = spValue.matchEntire(value)
            when {
                sp == null -> "$value: a text size must be a literal in sp (not dp, sdp, ssp or a reference)"
                sp.groupValues[1].toDoubleOrNull()?.let { it == it.toInt().toDouble() && it.toInt() in allowed } == true -> null
                sp.groupValues[1].toDoubleOrNull() == exception?.toDouble() -> null
                else -> "$value: not one of ${allowed.sorted().joinToString("/")} sp"
            }
        }.toList()
    }

    /** The same for setTextSize calls and Compose fontSize literals of a Java or Kotlin file. */
    private fun codeProblems(text: String): List<String> {
        val problems = mutableListOf<String>()
        Regex("""setTextSize\(([^)]*)\)""").findAll(text).forEach { call ->
            val args = call.groupValues[1]
            val size = Regex("""(\d+(?:\.\d+)?)f?\s*$""").find(args)?.groupValues?.get(1)?.toDoubleOrNull()
            val unitOk = !args.contains("COMPLEX_UNIT_DIP") && !args.contains("COMPLEX_UNIT_PX") &&
                !args.contains("COMPLEX_UNIT_DP")
            if (!unitOk) problems += "setTextSize($args): a text size must be in sp"
            else if (size == null || size != size.toInt().toDouble() || size.toInt() !in allowed)
                problems += "setTextSize($args): not one of ${allowed.sorted().joinToString("/")} sp"
        }
        Regex("""fontSize\s*=\s*([\d.]+)\s*\.\s*sp""").findAll(text).forEach { literal ->
            val size = literal.groupValues[1].toDoubleOrNull()
            if (size == null || size != size.toInt().toDouble() || size.toInt() !in allowed)
                problems += "fontSize = ${literal.groupValues[1]}.sp: not one of ${allowed.sorted().joinToString("/")} sp"
        }
        Regex("""fontSize\s*=\s*[\d.]+\s*\.\s*(?:dp|em)\b""").findAll(text).forEach {
            problems += "${it.value}: a text size must be in sp"
        }
        return problems
    }

    @Test
    fun everyTextSizeInResourcesIsOneOfTheFive() {
        val problems = xmlFiles().flatMap { file ->
            xmlProblems(file.readText(), exceptions[file.name]).map { "${file.relativeTo(srcDir)}: $it" }
        }
        assertTrue("Text sizes outside the scale:\n" + problems.joinToString("\n"), problems.isEmpty())
    }

    @Test
    fun noTextSizeIsSetFromCodeOutsideTheFive() {
        val problems = codeFiles().flatMap { file ->
            codeProblems(file.readText()).map { "${file.name}: $it" }
        }
        assertTrue("Text sizes outside the scale in code:\n" + problems.joinToString("\n"), problems.isEmpty())
    }

    @Test
    fun theComposeTextSizesAreTheViewsOnes() {
        assertEquals(
            allowed,
            setOf(
                CitharaTextSizes.HEADLINE, CitharaTextSizes.TITLE, CitharaTextSizes.BODY,
                CitharaTextSizes.SECONDARY, CitharaTextSizes.LABEL
            )
        )
    }

    @Test
    fun typographyDefinesTheFiveSizesAndEveryOldStyleFollowsOne() {
        val text = xmlComment.replace(File(resDir, "values/typography.xml").readText(), "")
        val styles = Regex("""<style\s+name="([^"]+)"(?:\s+parent="([^"]*)")?\s*(?:/>|>(.*?)</style>)""", RegexOption.DOT_MATCHES_ALL)
            .findAll(text).associate { it.groupValues[1] to Pair(it.groupValues[2], it.groupValues[3]) }

        val sizes = mapOf(
            "Text.Headline" to 28, "Text.Title" to 22, "Text.Body" to 16,
            "Text.Secondary" to 14, "Text.Label" to 12
        )
        sizes.forEach { (name, size) ->
            val body = styles[name]?.second ?: error("typography.xml has no $name")
            assertTrue("$name is not ${size}sp", body.contains(">${size}sp<"))
        }

        val old = listOf(
            "HeadlineLarge", "HeadlineMedium", "HeadlineSmall", "TitleLarge", "TitleMedium",
            "LabelExtraLarge", "LabelLarge", "LabelMedium", "LabelSmall", "LabelExtraSmall",
            "BodyLarge", "BodyMedium", "BodySmall"
        )
        old.forEach { name ->
            val parent = styles[name]?.first ?: error("typography.xml has no $name")
            assertTrue("$name must follow one of the five sizes, not $parent", parent in sizes.keys)
            assertTrue("$name sets a size of its own", !styles[name]!!.second.contains("textSize"))
        }
    }

    // The checker itself: it has to fail on what it is there to catch.

    @Test
    fun aThirteenSpLiteralFails() {
        assertEquals(1, xmlProblems("""<TextView android:textSize="13sp" />""").size)
        assertEquals(1, xmlProblems("""<style name="X"><item name="android:textSize">13sp</item></style>""").size)
    }

    @Test
    fun theFiveSizesPass() {
        allowed.forEach { assertTrue(xmlProblems("""<TextView android:textSize="${it}sp" />""").isEmpty()) }
    }

    @Test
    fun dimensionsInDpSdpSspAndReferencesFail() {
        listOf("14dp", "@dimen/_14sdp", "@dimen/_14ssp", "@dimen/some_size", "14", "14px", "14.5sp").forEach {
            assertEquals("$it must fail", 1, xmlProblems("""<TextView android:textSize="$it" />""").size)
        }
    }

    @Test
    fun aSizeInAnXmlCommentIsIgnored() {
        assertTrue(xmlProblems("""<!-- android:textSize="13sp" --><TextView android:textSize="14sp" />""").isEmpty())
    }

    @Test
    fun onlyTheNamedExceptionPasses() {
        assertTrue(xmlProblems("""<TextView android:textSize="48sp" />""", exception = 48).isEmpty())
        assertEquals(1, xmlProblems("""<TextView android:textSize="48sp" />""").size)
        assertEquals(1, xmlProblems("""<TextView android:textSize="50sp" />""", exception = 48).size)
    }

    @Test
    fun codeSizesOutsideTheFiveFail() {
        assertEquals(1, codeProblems("view.setTextSize(13)").size)
        assertEquals(1, codeProblems("view.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)").size)
        assertEquals(1, codeProblems("view.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14)").size)
        assertTrue(codeProblems("view.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)").isEmpty())
        assertEquals(1, codeProblems("TextStyle(fontSize = 13.sp)").size)
        assertEquals(1, codeProblems("Text(fontSize = 15.sp)").size)
        assertTrue(codeProblems("TextStyle(fontSize = 16.sp)").isEmpty())
    }
}
