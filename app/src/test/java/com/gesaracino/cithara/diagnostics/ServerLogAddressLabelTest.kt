package com.gesaracino.cithara.diagnostics

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.App
import com.gesaracino.cithara.util.Preferences
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Which requests the server log records, and how it labels them: the ones under the signed-in
 * server's address, with "-" (the report has no second address to tell apart); any other is not
 * recorded.
 */
@RunWith(AndroidJUnit4::class)
class ServerLogAddressLabelTest {
    @Before
    fun signedIn() {
        App.getInstance().preferences.edit().clear().commit()
        Preferences.setServer("https://music.example.org/navidrome")
    }

    @After
    fun clean() {
        App.getInstance().preferences.edit().clear().commit()
    }

    @Test
    fun aUrlUnderTheServerAddressIsLabelledWithADash() {
        assertEquals("-", ServerLog.addressLabel("https://music.example.org/navidrome/rest/ping"))
        assertEquals("-", ServerLog.addressLabel("https://music.example.org/navidrome"))
    }

    @Test
    fun aUrlElsewhereIsNotRecorded() {
        assertNull(ServerLog.addressLabel("https://other.example.org/navidrome/rest/ping"))
        assertNull(ServerLog.addressLabel("https://music.example.org/navidrome-two/rest/ping"))
    }

    @Test
    fun withNoServerNothingIsRecorded() {
        Preferences.setServer(null)

        assertNull(ServerLog.addressLabel("https://music.example.org/navidrome/rest/ping"))
    }
}
