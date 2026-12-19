package com.gesaracino.cithara.service

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.gesaracino.cithara.R
import com.gesaracino.cithara.core.network.ConnectionStatus
import com.gesaracino.cithara.core.network.FailureCause
import com.gesaracino.cithara.core.network.ServerProblem
import com.gesaracino.cithara.model.Server
import com.gesaracino.cithara.ui.offline.OfflineStatusText
import com.gesaracino.cithara.ui.server.ServerAddress
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

/**
 * Rule under test: an Android Auto text names the server only with a display name the user chose. A name derived from the
 * address (what the server form stores when none is typed) would put a host, IP address or port on the car's
 * screen, so the car uses the phone's wording for a server without a known name.
 */
@RunWith(RobolectricTestRunner::class)
class CarServerNameTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val notices = SessionNotices(context)

    private companion object {
        val ADDRESSES = listOf("https://music.example.invalid:4533", "http://192.0.2.10:4533", "https://[2001:db8::1]")
        val LEAKS = listOf("music.example.invalid", "192.0.2.10", "4533", "2001:db8", "example.invalid", "http")
        const val CHOSEN = "Home music"
        val STATUSES: List<ConnectionStatus?> = listOf(
            ConnectionStatus.Unreachable(FailureCause.HOST_NOT_FOUND),
            ConnectionStatus.Unreachable(FailureCause.TLS),
            ConnectionStatus.Unreachable(FailureCause.CONNECT_REFUSED),
            ConnectionStatus.ServerProblem(ServerProblem.GatewayError(502)),
            ConnectionStatus.ServerProblem(ServerProblem.NotSubsonic),
            ConnectionStatus.ServerProblem(ServerProblem.AddressRedirects("https://other.example.invalid:4533")),
            ConnectionStatus.SignInNeeded,
            ConnectionStatus.Online,
            null,
        )
    }

    private fun server(name: String, address: String) =
        Server("id", name, "user", "pw", address, 0L, false, null)

    private fun assertNoLeak(text: String, what: String) {
        for (leak in LEAKS) assertFalse("'$leak' in '$text' ($what)", text.contains(leak, ignoreCase = true))
    }

    // ---- the helper ----

    @Test
    fun aNameDerivedFromTheAddressIsNotForTheCar() {
        for (address in ADDRESSES) {
            assertNull(address, CarServerName.of(server(ServerAddress.defaultName(address), address)))
            assertNull(address, CarServerName.of(ServerAddress.defaultName(address), address))
        }
    }

    @Test
    fun theDerivedNameIsRecognisedWhateverTheCaseOrSpaces() {
        assertNull(CarServerName.of(" Music.Example.Invalid:4533 ", "https://music.example.invalid:4533"))
        // the form saves the typed address with a trailing path or credentials removed from the name
        assertNull(CarServerName.of("music.example.invalid:4533", "https://user@music.example.invalid:4533/rest/"))
    }

    @Test
    fun aNameTheUserChoseIsKept() {
        for (address in ADDRESSES) assertEquals(CHOSEN, CarServerName.of(server(CHOSEN, address)))
        assertEquals(CHOSEN, CarServerName.of(CHOSEN, null))
    }

    @Test
    fun aMissingOrBlankNameStaysMissing() {
        assertNull(CarServerName.of(null as Server?))
        assertNull(CarServerName.of(null, "https://music.example.invalid"))
        assertNull(CarServerName.of("", "https://music.example.invalid"))
        assertNull(CarServerName.of("   ", "https://music.example.invalid"))
    }

    @Test
    fun theStoredServerIsNotChanged() {
        val derived = server(ServerAddress.defaultName(ADDRESSES[0]), ADDRESSES[0])
        val copy = derived.copy()
        CarServerName.of(derived)
        assertEquals(copy, derived)
    }

    @Test
    fun anAddressLikeNameThatIsNotTheCurrentDerivedOneGivesTheGenericNotice() {
        // derived from an old address (address edited or redirected), or a duplicate of one
        val stale = server("Copy of 192.0.2.99:4533", ADDRESSES[0])
        val name = CarServerName.of(stale)
        assertNull(name)
        for (status in STATUSES) {
            assertEquals(
                notices.serverNotAnswering(null, status).message,
                notices.serverNotAnswering(name, status).message
            )
            assertNoLeak(notices.serverNotAnswering(name, status).message, "$status")
            assertNoLeak(notices.serverTitle(false, name, status), "$status")
        }
    }

    // ---- every notice that names the server, for every status ----

    @Test
    fun everyNoticeUsesTheGenericTextForADerivedName() {
        for (address in ADDRESSES) {
            val name = CarServerName.of(server(ServerAddress.defaultName(address), address))
            for (status in STATUSES) {
                val generic = notices.serverNotAnswering(null, status).message
                val texts = listOf(
                    notices.serverNotAnswering(name, status).message,
                    notices.serverTitle(false, name, status),
                    notices.mixOffline(false, name, status).message,
                )
                for (text in texts) {
                    assertEquals("$address / $status", generic, text)
                    assertNoLeak(text, "$address / $status")
                }
            }
        }
    }

    private fun phoneTitle(status: ConnectionStatus, name: String?): String {
        val sheet = OfflineStatusText.of(status, null, name)
        return if (sheet.titleTakesName) context.getString(sheet.title, name) else context.getString(sheet.title)
    }

    /** What the notice says for [name]: the phone's sheet title for the statuses it shares, else "isn't answering". */
    private fun expected(status: ConnectionStatus?, name: String): String {
        val shared = status is ConnectionStatus.Unreachable ||
            (status is ConnectionStatus.ServerProblem &&
                (status.problem is ServerProblem.GatewayError || status.problem == ServerProblem.NotSubsonic))
        return if (shared) phoneTitle(status, name) else context.getString(R.string.offline_sheet_server_title, name)
    }

    @Test
    fun aChosenNameIsKeptInEveryNoticeAndAMissingNameIsUnchanged() {
        for (address in ADDRESSES) {
            val chosen = CarServerName.of(server(CHOSEN, address))
            for (status in STATUSES) {
                for (text in listOf(
                    notices.serverNotAnswering(chosen, status).message,
                    notices.serverTitle(false, chosen, status),
                    notices.mixOffline(false, chosen, status).message,
                )) {
                    assertEquals("$address / $status", expected(status, CHOSEN), text)
                    assertNoLeak(text, "$address / $status")
                }
            }
        }
        for (status in STATUSES) {
            assertEquals(
                notices.serverNotAnswering(null, status).message,
                notices.serverNotAnswering(CarServerName.of(null as Server?), status).message
            )
        }
    }

    @Test
    fun theGenericWordingIsThePhonesNoServerString() {
        assertEquals(
            context.getString(R.string.offline_sheet_server_title_no_server),
            notices.serverNotAnswering(CarServerName.of(ServerAddress.defaultName(ADDRESSES[0]), ADDRESSES[0]), null).message
        )
    }

    // ---- the data-minimization check: the session exposes no host, IP, port, URL or credential in any notice or extras ----

    @Test
    fun noNoticeNorExtrasCarryAHostForADerivedName() {
        for (address in ADDRESSES) {
            val name = CarServerName.of(server(ServerAddress.defaultName(address), address))
            for (status in STATUSES) for (error in listOf(
                notices.serverNotAnswering(name, status), notices.mixOffline(false, name, status)
            )) {
                assertNoLeak(error.message, "$address / $status")
                assertTrue(error.extras.isEmpty)
            }
        }
    }

    // ---- both providers of the name go through the helper ----

    @Test
    fun bothProvidersOfTheNameUseTheHelperAndNothingElseReadsTheStoredName() {
        val root = listOf(".", "app").map { File(it) }.first { File(it, "src/main/java").isDirectory }
        val dirs = listOf("src/main/java/com/gesaracino/cithara/service", "src/full/java/com/gesaracino/cithara/service")
        val files = dirs.flatMap { File(root, it).walkTopDown().filter { f -> f.extension == "kt" }.toList() }
        assertTrue(files.size > 5)
        val readers = files.filter { it.name != "CarServerName.kt" }
            .filter { f -> f.readLines().any { l -> l.contains("?.serverName") || l.contains(".serverName }") } }
        assertEquals("a service source reads the stored server name: ${readers.map { it.name }}", 0, readers.size)
        for (name in listOf("BaseSessionCallback.kt", "CarBrowseFallback.kt")) {
            val file = files.first { it.name == name }
            assertTrue("$name uses CarServerName.active()", file.readText().contains("CarServerName.active()"))
        }
    }
}
