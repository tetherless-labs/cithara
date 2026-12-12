package com.gesaracino.cithara.ui.server

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.App
import com.gesaracino.cithara.model.Server
import com.gesaracino.cithara.service.QueueCredentials
import com.gesaracino.cithara.service.QueueRemapSignals
import com.gesaracino.cithara.subsonic.utils.StringUtil
import com.gesaracino.cithara.util.Preferences
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** F-003: saving the form of the signed-in server replaces the sign-in method and the token pair; any other server changes nothing. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [33])
class EditedServerSessionTest {

    private fun server(id: String, password: String, legacy: Boolean) = Server(
        serverId = id,
        serverName = "n",
        username = "listener",
        password = password,
        address = "https://music.example.test",
        timestamp = 0L,
        isLowSecurity = legacy,
        clientCert = null,
        customHeaders = null,
    )

    @Before
    fun signIn() {
        Preferences.setServerId("A")
        Preferences.setServer("https://music.example.test")
        Preferences.setUser("listener")
        Preferences.setPassword("old")
        Preferences.setLowSecurity(false)
        Preferences.setToken("oldtoken")
        Preferences.setSalt("oldsalt")
    }

    @After
    fun clear() {
        Preferences.setServerId(null)
        Preferences.setToken(null)
        Preferences.setSalt(null)
        Preferences.setPassword(null)
        Preferences.setLowSecurity(false)
        App.getSubsonicClientInstance(true)
    }

    @Test
    fun theSignedInServerGetsANewPairMadeFromTheSavedPassword() {
        assertTrue(EditedServerSession.applyIfSignedIn(server("A", "new", legacy = false)))

        assertEquals("new", Preferences.getPassword())
        val salt = Preferences.getSalt()
        assertNotEquals("oldsalt", salt)
        assertEquals(StringUtil.tokenize("new" + salt), Preferences.getToken())
    }

    @Test
    fun theLegacyChoiceIsSavedAndLeavesNoPair() {
        assertTrue(EditedServerSession.applyIfSignedIn(server("A", "new", legacy = true)))

        assertTrue(Preferences.isLowScurity())
        assertNull(Preferences.getToken())
        assertNull(Preferences.getSalt())
    }

    @Test
    fun aServerThatIsNotSignedInChangesNoSessionPreference() {
        assertFalse(EditedServerSession.applyIfSignedIn(server("B", "other", legacy = true)))

        assertEquals("A", Preferences.getServerId())
        assertEquals("old", Preferences.getPassword())
        assertFalse(Preferences.isLowScurity())
        assertEquals("oldtoken", Preferences.getToken())
        assertEquals("oldsalt", Preferences.getSalt())
    }

    @Test
    fun aListeningServiceIsToldOnlyForTheSignedInServer() {
        var told = 0
        val listener = Runnable { told++ }
        QueueRemapSignals.registerCredentials(listener)
        try {
            EditedServerSession.applyIfSignedIn(server("B", "x", legacy = false))
            assertEquals(0, told)
            EditedServerSession.applyIfSignedIn(server("A", "x", legacy = false))
            assertEquals(1, told)
        } finally {
            QueueRemapSignals.unregisterCredentials(listener)
        }
        // With nobody listening nothing happens and nothing fails.
        EditedServerSession.applyIfSignedIn(server("A", "y", legacy = false))
        assertEquals(1, told)
    }

    @Test
    fun aQueuedStreamAddressGetsTheNewCredentialsAndOthersStay() {
        val base = "https://music.example.test/rest/"
        val params = mapOf("u" to "listener", "s" to "newsalt", "t" to "newtoken", "v" to "1.16.1", "c" to "Cithara")
        val stream = base + "stream?u=listener&s=oldsalt&t=oldtoken&v=1.16.1&c=Cithara&id=42&maxBitRate=0&format=raw"

        val fresh = QueueCredentials.refreshed(stream, base, params)!!
        assertTrue(fresh.contains("t=newtoken") && fresh.contains("s=newsalt"))
        assertFalse(fresh.contains("oldtoken"))
        assertTrue(fresh.contains("id=42") && fresh.contains("maxBitRate=0") && fresh.contains("format=raw"))

        // An internet radio, a file and another server's address are never given this server's credentials.
        assertNull(QueueCredentials.refreshed("https://radio.example.test/live.mp3", base, params))
        assertNull(QueueCredentials.refreshed("file:///data/a.mp3", base, params))
        assertNull(QueueCredentials.refreshed("https://other.example.test/rest/stream?id=1", base, params))
        assertNull(QueueCredentials.refreshed(null, base, params))
        // Nothing to offer (no session): the address stays.
        assertNull(QueueCredentials.refreshed(stream, base, mapOf("u" to "listener")))
    }
}
