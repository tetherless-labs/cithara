package com.gesaracino.cithara.service

import android.content.Context
import android.content.res.Configuration
import androidx.test.core.app.ApplicationProvider
import com.gesaracino.cithara.R
import com.gesaracino.cithara.model.Server
import com.gesaracino.cithara.ui.server.ServerAddress
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.util.Locale

/**
 * The car gets no server name that is, or contains, a network address, after removing duplication prefixes
 * ("Copy of ...") of every app language at any depth, whatever the server's current address is.
 */
@RunWith(RobolectricTestRunner::class)
class CarServerNameAddressTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val current = "https://music.example.invalid:4533"

    /** The real `server_form_copy_of` pattern of the default resources and of every `values-*` directory that translates it. */
    private fun copyOfPatterns(): Map<String, String> {
        val root = listOf(".", "app").map { File(it) }.first { File(it, "src/main/res").isDirectory }
        val tags = File(root, "src/main/res").listFiles()!!
            .filter { it.name.startsWith("values-") && File(it, "strings.xml").isFile && File(it, "strings.xml").readText().contains("name=\"server_form_copy_of\"") }
            .map { it.name.removePrefix("values-") }
            .map { q -> if (q.startsWith("b+")) q.removePrefix("b+").replace('+', '-') else q.replace("-r", "-") }
        val patterns = linkedMapOf<String, String>()
        for (tag in listOf("en") + tags) {
            val config = Configuration(context.resources.configuration).apply { setLocale(Locale.forLanguageTag(tag)) }
            patterns[tag] = context.createConfigurationContext(config).getString(R.string.server_form_copy_of, "%s")
        }
        return patterns
    }

    private fun server(name: String, address: String = current) = Server("id", name, "u", "p", address, 0L, false, null)

    @Test
    fun everyAppLanguageContributesItsRealCopyOfPattern() {
        val patterns = copyOfPatterns()
        assertTrue("locales found: ${patterns.keys}", patterns.size >= 19)
        // the translations really differ, so the iteration below tests more than one prefix
        assertTrue(patterns.values.toSet().size >= 10)
    }

    @Test
    fun aDuplicateOfAnAddressNameIsReplacedInEveryLanguageAndAtEveryDepth() {
        val patterns = copyOfPatterns().values.toList()
        for (address in listOf("192.0.2.10", "192.0.2.10:4533", "music.example.invalid", "nas.local", "[2001:db8::1]:4533", "https://user:pw@nas.local/rest")) {
            for (pattern in patterns) {
                var name = address
                for (level in 1..3) {
                    name = pattern.format(name)
                    assertNull("level $level: $name", CarServerName.of(name, current))
                    assertNull("level $level: $name", CarServerName.of(server(name)))
                }
            }
        }
    }

    @Test
    fun mixedLanguagesAcrossLevelsAreReplaced() {
        val patterns = copyOfPatterns().values.toList()
        var name = "192.0.2.10"
        for (i in patterns.indices) name = patterns[(i * 7) % patterns.size].format(name)
        assertNull(name, CarServerName.of(name, current))
    }

    @Test
    fun aDuplicateOfAPlainNameIsKept() {
        for (pattern in copyOfPatterns().values) {
            val once = pattern.format("Home music")
            val twice = pattern.format(once)
            assertEquals(once, CarServerName.of(once, current))
            assertEquals(twice, CarServerName.of(twice, current))
        }
    }

    @Test
    fun aNameDerivedFromAnOldAddressIsReplacedAfterAnAddressChange() {
        val old = "http://192.0.2.10:4533"
        assertNull(CarServerName.of(ServerAddress.defaultName(old), current))
        assertNull(CarServerName.of(server(ServerAddress.defaultName(old), "https://other.example.invalid")))
        assertNull(CarServerName.of(server(ServerAddress.defaultName("https://old.example.invalid/rest"), "http://192.0.2.99:4533")))
    }

    @Test
    fun aNameKeptAcrossARedirectIsReplaced() {
        // the redirect fix replaces the address and keeps the name, which was derived from the old address
        val oldAddress = "http://nas.local:4533"
        val redirected = "https://music.example.invalid"
        val kept = Server("id", ServerAddress.defaultName(oldAddress), "u", "p", redirected, 0L, false, null)
        assertNull(CarServerName.of(kept))
        assertNull(CarServerName.of(kept.copy(serverName = "Copy of " + kept.serverName)))
    }

    @Test
    fun theCurrentDerivedNameRuleStillHolds() {
        for (address in listOf("https://music.example.invalid:4533", "http://192.0.2.10:4533", "https://[2001:db8::1]", "https://music")) {
            assertNull(address, CarServerName.of(ServerAddress.defaultName(address), address))
        }
        // a single-label host without a port is the derived name of its address, so it is still replaced
        assertNull(CarServerName.of("MUSIC", "http://music"))
        assertEquals("MUSIC", CarServerName.of("MUSIC", "http://other"))
    }

    @Test
    fun aChosenNameIsKeptWithItsSpacingAndCase() {
        assertEquals(" Home music ", CarServerName.of(" Home music ", current))
        assertEquals("NAS", CarServerName.of("NAS", current))
        assertEquals("Music v1.2", CarServerName.of("Music v1.2", current))
        assertEquals("音楽", CarServerName.of("音楽", current))
        assertEquals("Музыка", CarServerName.of("Музыка", current))
        assertNull(CarServerName.of("  ", current))
        assertNull(CarServerName.of(null, current))
    }

    @Test
    fun aVeryLongNameIsJudgedWithoutFailing() {
        val long = "a b ".repeat(20000).trim()
        assertEquals(long, CarServerName.of(long, current))
        assertNull(CarServerName.of("a b ".repeat(20000) + "nas.local", current))
    }
}
