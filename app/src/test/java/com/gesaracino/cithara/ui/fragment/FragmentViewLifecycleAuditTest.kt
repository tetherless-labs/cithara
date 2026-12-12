package com.gesaracino.cithara.ui.fragment

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * A fragment has no view lifecycle in onCreate: getViewLifecycleOwner() there throws
 * IllegalStateException. Fails when a fragment source calls it inside onCreate(...) or inside a
 * method that onCreate calls by name (transitively) in the same file.
 */
class FragmentViewLifecycleAuditTest {
    private val dir = File("src/main/java/com/gesaracino/cithara/ui/fragment")

    /** Source with comments and string/char literals blanked, so braces and names inside them are ignored. */
    private fun stripped(src: String): String {
        val out = StringBuilder()
        var i = 0
        while (i < src.length) {
            val c = src[i]
            val n = if (i + 1 < src.length) src[i + 1] else ' '
            when {
                c == '/' && n == '/' -> { while (i < src.length && src[i] != '\n') i++ }
                c == '/' && n == '*' -> {
                    i += 2
                    while (i + 1 < src.length && !(src[i] == '*' && src[i + 1] == '/')) i++
                    i += 2
                }
                c == '"' || c == '\'' -> {
                    out.append(' ')
                    i++
                    while (i < src.length && src[i] != c) { if (src[i] == '\\') i++; i++ }
                    i++
                }
                else -> { out.append(c); i++ }
            }
        }
        return out.toString()
    }

    /** Body (between the braces) of every method declaration, by name; overloads are concatenated. */
    private fun methodBodies(code: String): Map<String, String> {
        val result = HashMap<String, String>()
        val header = Regex("""(?:^|[;{}\s])(?:(?:public|private|protected|static|final|override|fun|void|synchronized)\s+)+(?:[\w<>\[\],.?]+\s+)?(\w+)\s*\([^;{}()]*(?:\([^)]*\)[^;{}()]*)*\)\s*(?:throws [\w., ]+)?\s*\{""")
        for (m in header.findAll(code)) {
            val start = m.range.last
            var depth = 0
            var i = start
            while (i < code.length) {
                if (code[i] == '{') depth++
                if (code[i] == '}') { depth--; if (depth == 0) break }
                i++
            }
            val name = m.groupValues[1]
            result[name] = (result[name] ?: "") + code.substring(start + 1, i.coerceAtMost(code.length))
        }
        return result
    }

    private fun violations(fileName: String, src: String): List<String> {
        val bodies = methodBodies(stripped(src))
        val create = bodies["onCreate"] ?: return emptyList()
        val reached = LinkedHashSet<String>()
        val queue = ArrayDeque(listOf("onCreate"))
        while (queue.isNotEmpty()) {
            val name = queue.removeFirst()
            if (!reached.add(name)) continue
            val body = if (name == "onCreate") create else bodies[name] ?: continue
            for (other in bodies.keys) {
                if (other != "onCreate" && Regex("""\b$other\s*\(""").containsMatchIn(body)) queue.add(other)
            }
        }
        return reached.filter { (bodies[it] ?: "").let { b -> Regex("""getViewLifecycleOwner\s*\(""").containsMatchIn(b) } }
            .map { "$fileName: getViewLifecycleOwner() in $it, reached from onCreate" }
    }

    @Test fun noFragmentUsesTheViewLifecycleOwnerFromOnCreate() {
        val files = dir.walkTopDown().filter { it.isFile && (it.extension == "java" || it.extension == "kt") }.toList()
        assertTrue("no fragment sources found under ${dir.absolutePath}", files.size > 10)
        val found = files.flatMap { violations(it.name, it.readText()) }
        assertTrue(found.joinToString("\n"), found.isEmpty())
    }

    @Test fun theAuditSeesTheBugItGuardsAgainst() {
        val bad = """
            public class F extends Fragment {
                // getViewLifecycleOwner() in a comment is fine
                public void onCreate(Bundle b) { super.onCreate(b); initData(); }
                private void initData() { live.observe(getViewLifecycleOwner(), x -> { }); }
                public void onViewCreated(View v, Bundle b) { live.observe(getViewLifecycleOwner(), x -> { }); }
            }
        """.trimIndent()
        val good = bad.replace("initData(); }", "}")
        assertTrue(violations("F.java", bad).isNotEmpty())
        assertTrue(violations("F.java", good).isEmpty())
    }
}
