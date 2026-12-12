package com.gesaracino.cithara.util

import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.subsonic.models.InternetRadioStation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith

/**
 * LIB-003 (F-17, SUB-RESP-002): a radio station the server returns without `streamUrl` is mapped
 * to an item with no address (it fails to play, as an unreachable stream does), never an exception.
 */
@RunWith(AndroidJUnit4::class)
class MappingUtilNullFieldsTest {
    @Test
    fun aStationWithoutStreamUrlMapsWithoutThrowing() {
        val item = MappingUtil.mapInternetRadioStation(InternetRadioStation(id = "r1", name = "Radio One"))

        assertNotNull(item)
        assertEquals("r1", item.mediaId)
        assertEquals("Radio One", item.mediaMetadata.title.toString())
        assertEquals(Uri.EMPTY, item.localConfiguration!!.uri)
    }

    @Test
    fun aStationWithStreamUrlKeepsIt() {
        val item = MappingUtil.mapInternetRadioStation(
            InternetRadioStation(id = "r1", name = "Radio One", streamUrl = "https://radio.example.test/live")
        )

        assertEquals(Uri.parse("https://radio.example.test/live"), item.localConfiguration!!.uri)
    }
}
