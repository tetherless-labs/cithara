package com.gesaracino.cithara.service

import android.content.Context
import androidx.media3.session.MediaConstants
import androidx.media3.session.SessionError
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.R
import com.gesaracino.cithara.core.network.ConnectionStatus
import com.gesaracino.cithara.core.network.FailureCause
import com.gesaracino.cithara.model.Server
import com.gesaracino.cithara.ui.server.ServerAddress
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith

/** The rule that the car names the server only by a display name the user chose, for the Full flavour's car paths: browse message rows, voice-command errors and offline-search headings. */
@RunWith(AndroidJUnit4::class)
class CarServerNameBrowseTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val messages = CarBrowseMessages(context)

    private companion object {
        val ADDRESSES = listOf("https://music.example.invalid:4533", "http://192.0.2.10:4533", "https://[2001:db8::1]")
        val LEAKS = listOf("music.example.invalid", "192.0.2.10", "4533", "2001:db8")
        const val CHOSEN = "Home music"
        val STATUSES: List<ConnectionStatus?> = listOf(
            ConnectionStatus.Unreachable(FailureCause.HOST_NOT_FOUND),
            ConnectionStatus.Unreachable(FailureCause.TLS),
            ConnectionStatus.SignInNeeded,
            null,
        )
    }

    private fun carName(name: String, address: String) =
        CarServerName.of(Server("id", name, "u", "p", address, 0L, false, null))

    /** The heading the car shows above the row. */
    private fun rowText(noNetwork: Boolean, name: String?, status: ConnectionStatus?): String =
        messages.messageRow(noNetwork, name, status).value!!.single().mediaMetadata.extras!!
            .getString(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_GROUP_TITLE)!!

    private fun assertNoLeak(text: String) {
        for (leak in LEAKS) assertFalse("'$leak' in '$text'", text.contains(leak, ignoreCase = true))
    }

    @Test
    fun aDerivedNameGivesTheGenericTextOnEveryCarPath() {
        val noServer = context.getString(R.string.offline_sheet_server_title_no_server)
        val noMatch = context.getString(R.string.search_server_silent_no_match_no_name)
        for (address in ADDRESSES) {
            val name = carName(ServerAddress.defaultName(address), address)
            for (status in STATUSES) {
                val generic = messages.serverUnavailable(false, null, status).message
                assertEquals("$address / $status", generic, messages.serverUnavailable(false, name, status).message)
                assertEquals("$address / $status", rowText(false, null, status), rowText(false, name, status))
                assertNoLeak(rowText(false, name, status))
                assertNoLeak(messages.serverUnavailable(false, name, status).message)
            }
            assertEquals(noServer, rowText(false, name, null))
            assertEquals(noMatch, messages.noMatchHeading(false, name))
            assertNoLeak(messages.noMatchHeading(false, name))
        }
    }

    @Test
    fun anAddressLikeNameThatIsNotTheCurrentDerivedOneGivesTheGenericTextOnEveryCarPath() {
        // a name derived from an old address, and a duplicate of it (the car shows no server name that is or contains a network address)
        for (stale in listOf("old.example.invalid:4533", "Copy of old.example.invalid:4533", "https://user:secret@old.example.invalid/rest")) {
            val name = carName(stale, ADDRESSES[0])
            assertEquals(context.getString(R.string.offline_sheet_server_title_no_server), rowText(false, name, null))
            assertEquals(
                context.getString(R.string.search_server_silent_no_match_no_name), messages.noMatchHeading(false, name)
            )
            assertEquals(
                messages.serverUnavailable(false, null, null).message, messages.serverUnavailable(false, name, null).message
            )
            assertFalse(rowText(false, name, null).contains("old.example", ignoreCase = true))
        }
    }

    @Test
    fun aChosenNameIsKeptOnEveryCarPath() {
        for (address in ADDRESSES) {
            val name = carName(CHOSEN, address)
            assertEquals(context.getString(R.string.offline_sheet_server_title, CHOSEN), rowText(false, name, null))
            assertEquals(
                context.getString(R.string.offline_sheet_server_title, CHOSEN),
                messages.serverUnavailable(false, name, null).message
            )
            assertEquals(
                context.getString(R.string.search_server_silent_no_match, CHOSEN), messages.noMatchHeading(false, name)
            )
            assertEquals(SessionError.ERROR_IO, messages.serverUnavailable(false, name, null).code)
        }
    }

    @Test
    fun aMissingNameIsUnchangedOnEveryCarPath() {
        assertEquals(context.getString(R.string.offline_sheet_server_title_no_server), rowText(false, null, null))
        assertEquals(
            context.getString(R.string.search_server_silent_no_match_no_name), messages.noMatchHeading(false, null)
        )
        assertEquals(
            context.getString(R.string.search_server_silent_no_match_no_name), messages.noMatchHeading(false, "  ")
        )
        assertEquals(
            context.getString(R.string.offline_sheet_server_title_no_server), messages.serverUnavailable(false, null, null).message
        )
    }
}
