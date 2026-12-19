package com.gesaracino.cithara.subsonic.profile

import android.content.Context
import android.content.SharedPreferences
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * AC-029.4: a profile written by a development build that stored the removed `operationAvailability` field (the
 * operational-availability circuit breaker) loads normally. The field is ignored, every other field is kept, and the
 * next write no longer carries the field.
 */
@RunWith(AndroidJUnit4::class)
class DevelopmentProfileCompatibilityTest {
    private lateinit var prefs: SharedPreferences
    private lateinit var store: ServerProfileStore

    @Before
    fun setUp() {
        val context: Context = ApplicationProvider.getApplicationContext()
        prefs = context.getSharedPreferences(ServerProfileStore.FILE_NAME, Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
        store = ServerProfileStore(prefs)
    }

    // The JSON of a development build: every field of the profile, plus the map of availability records (an open one,
    // a counted closed one, a malformed one and a null) that no code reads any more.
    private val developmentJson = """
        {"openSubsonic":true,"type":"navidrome","serverVersion":"0.64.2","apiVersion":"1.16.1",
         "extensions":{"transcodeOffload":[1]},
         "unsupportedOperations":{"getPodcasts":{"learntAt":11,"serverVersion":"0.64.2"}},
         "refreshedAt":42,
         "supportedOperations":{"getInternetRadioStations":{"learntAt":22,"serverVersion":"0.64.2"}},
         "operationAvailability":{
           "getInternetRadioStations":{"consecutiveFailures":3,"openUntil":9,"cooldownMillis":900000,"serverVersion":"0.64.2","updatedAt":5},
           "getPodcasts":{"consecutiveFailures":1,"updatedAt":2},
           "broken":{"updatedAt":1},
           "nul":null}}
    """.trimIndent()

    private val expected = ServerProfile(
        openSubsonic = true, type = "navidrome", serverVersion = "0.64.2", apiVersion = "1.16.1",
        extensions = mapOf("transcodeOffload" to listOf(1)),
        unsupportedOperations = mapOf("getPodcasts" to UnsupportedOperation(11L, "0.64.2")),
        refreshedAt = 42L,
        supportedOperations = mapOf("getInternetRadioStations" to SupportedOperation(22L, "0.64.2")),
    )

    @Test
    fun aProfileWithTheRemovedFieldLoadsWithEveryOtherFieldKept() {
        prefs.edit().putString("srv", developmentJson).commit()

        assertEquals(expected, store.get("srv"))
    }

    @Test
    fun theNextWriteNoLongerCarriesTheField() {
        prefs.edit().putString("srv", developmentJson).commit()

        store.update("srv") { it.copy(refreshedAt = 43L) }

        val json = prefs.getString("srv", null)!!
        assertFalse("the removed field is still written: $json", json.contains("operationAvailability"))
        val written = JsonParser.parseString(json).asJsonObject
        assertEquals("navidrome", written.get("type").asString)
        assertEquals(43L, written.get("refreshedAt").asLong)
        assertTrue(written.has("supportedOperations") && written.has("unsupportedOperations"))
        assertEquals(expected.copy(refreshedAt = 43L), store.get("srv"))
    }

    @Test
    fun aNullFieldAndAnEmptyMapAreIgnoredToo() {
        prefs.edit().putString("a", """{"type":"x","operationAvailability":null}""").putString("b", """{"type":"x","operationAvailability":{}}""").commit()

        assertEquals(ServerProfile(type = "x"), store.get("a"))
        assertEquals(ServerProfile(type = "x"), store.get("b"))
    }
}
