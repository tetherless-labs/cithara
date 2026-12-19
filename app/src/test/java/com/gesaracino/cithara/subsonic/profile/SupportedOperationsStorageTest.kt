package com.gesaracino.cithara.subsonic.profile

import android.content.Context
import android.content.SharedPreferences
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.gson.Gson
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** The stored positive records are an additive JSON field: old JSON loads as before, new JSON is ignorable by old code. */
@RunWith(AndroidJUnit4::class)
class SupportedOperationsStorageTest {
    private lateinit var prefs: SharedPreferences
    private lateinit var store: ServerProfileStore

    @Before
    fun setUp() {
        val context: Context = ApplicationProvider.getApplicationContext()
        prefs = context.getSharedPreferences(ServerProfileStore.FILE_NAME, Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
        store = ServerProfileStore(prefs)
    }

    private val oldJson =
        """{"openSubsonic":true,"type":"x","serverVersion":"1.2","apiVersion":"1.16.1","extensions":{"songLyrics":[1]},"refreshedAt":42}"""

    private val oldProfile = ServerProfile(
        openSubsonic = true, type = "x", serverVersion = "1.2", apiVersion = "1.16.1",
        extensions = mapOf("songLyrics" to listOf(1)), refreshedAt = 42L,
    )

    @Test
    fun aProfileWrittenBeforeTheFieldLoadsWithAnEmptyMap() {
        prefs.edit().putString("srv", oldJson).commit()
        val profile = store.get("srv")
        assertTrue(profile.supportedOperations.isEmpty())
        assertEquals(oldProfile, profile)
    }

    @Test
    fun anOldProfileWithLegacyRecordsKeepsThemAndGetsNoPositiveRecords() {
        prefs.edit().putString(
            "srv",
            """{"type":"x","unsupportedOperations":{"getPodcasts":{"learntAt":5,"serverVersion":"1.2"}},"refreshedAt":7}""",
        ).commit()
        val profile = store.get("srv")
        assertEquals(mapOf("getPodcasts" to UnsupportedOperation(5L, "1.2")), profile.unsupportedOperations)
        assertTrue(profile.supportedOperations.isEmpty())
        assertEquals(7L, profile.refreshedAt)
    }

    @Test
    fun aNewProfileLoadsItsPositiveRecords() {
        prefs.edit().putString(
            "srv",
            """{"type":"x","serverVersion":"1.2","supportedOperations":{"getInternetRadioStations":{"learntAt":9,"serverVersion":"1.2"},"a":{"learntAt":3}}}""",
        ).commit()
        val profile = store.get("srv")
        assertEquals(
            mapOf("getInternetRadioStations" to SupportedOperation(9L, "1.2"), "a" to SupportedOperation(3L, null)),
            profile.supportedOperations,
        )
        assertEquals("1.2", profile.serverVersion)
    }

    @Test
    fun aNullFieldLoadsAnEmptyMapAndTheRestIsUnchanged() {
        prefs.edit().putString("srv", oldJson.dropLast(1) + ""","supportedOperations":null}""").commit()
        assertEquals(oldProfile, store.get("srv"))
    }

    @Test
    fun nullOrTimelessEntriesAreDropped() {
        prefs.edit().putString("srv", """{"supportedOperations":{"a":null,"b":{},"":{"learntAt":1},"c":{"learntAt":2}}}""").commit()
        assertEquals(mapOf("c" to SupportedOperation(2L, null)), store.get("srv").supportedOperations)
    }

    @Test
    fun theFieldSurvivesARoundTrip() {
        val profile = oldProfile.copy(supportedOperations = mapOf("op" to SupportedOperation(5L, "1.2")))
        store.put("srv", profile)
        assertEquals(profile, ServerProfileStore(prefs).get("srv"))
    }

    /** The stored shape as it was before the field existed. */
    private class OldStoredProfile(
        val openSubsonic: Boolean? = null,
        val type: String? = null,
        val serverVersion: String? = null,
        val apiVersion: String? = null,
        val extensions: Map<String, List<Int?>?>? = null,
        val refreshedAt: Long? = null,
    )

    @Test
    fun newJsonStillDecodesInCodeThatDoesNotKnowTheField() {
        store.put("srv", oldProfile.copy(supportedOperations = mapOf("op" to SupportedOperation(5L, "1.2"))))
        val json = prefs.getString("srv", null)!!
        assertTrue(json.contains("supportedOperations"))

        val old = Gson().fromJson(json, OldStoredProfile::class.java)
        assertEquals("x", old.type)
        assertEquals("1.2", old.serverVersion)
        assertEquals(42L, old.refreshedAt)
        assertEquals(mapOf("songLyrics" to listOf(1)), old.extensions)
    }
}
