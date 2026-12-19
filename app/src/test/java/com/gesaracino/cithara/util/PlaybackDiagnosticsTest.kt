package com.gesaracino.cithara.util

import android.os.Bundle
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Classification reads the structured fields of an exposed error, the texts of a raw one. */
@RunWith(AndroidJUnit4::class)
@androidx.annotation.OptIn(UnstableApi::class)
class PlaybackDiagnosticsTest {
    private fun exposed(sentence: String, extras: Bundle) =
        object : PlaybackException(sentence, null, ERROR_CODE_IO_UNSPECIFIED, extras, 0L) {}

    @Test
    fun anExposedErrorReadsItsStructuredFieldsNotItsSentence() {
        val extras = Bundle().apply {
            putBoolean(PlaybackDiagnostics.CLASSIFIED, true)
            putInt(PlaybackDiagnostics.HTTP_STATUS, 503)
        }
        val error = exposed("Response code: 404 Subsonic error 70", extras)

        assertEquals(503, PlaybackFailure.httpStatusOf(error))
        assertNull(PlaybackFailure.subsonicCodeOf(error))
    }

    @Test
    fun anExposedErrorWithNoFieldsReadsNullNeverItsSentence() {
        val error = exposed("Response code: 404 Subsonic error 70", Bundle().apply { putBoolean(PlaybackDiagnostics.CLASSIFIED, true) })

        assertNull(PlaybackFailure.httpStatusOf(error))
        assertNull(PlaybackFailure.subsonicCodeOf(error))
    }

    @Test
    fun aRawErrorReadsItsOwnMessageAndCause() {
        val error = PlaybackException("Response code: 404", java.io.IOException("Subsonic error 70"), PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS)

        assertFalse(PlaybackDiagnostics.classifiedExtrasOf(error) != null)
        assertEquals(404, PlaybackFailure.httpStatusOf(error))
        assertEquals(70, PlaybackFailure.subsonicCodeOf(error))
    }

    @Test
    fun theStructuredExtrasHoldTheMarkerAndNumbersOnly() {
        val error = PlaybackException("Response code: 503 Subsonic error 40 at https://h/rest?u=a&t=b", null, PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS)
        val extras = PlaybackDiagnostics.structuredExtrasOf(error)

        assertEquals(setOf(PlaybackDiagnostics.CLASSIFIED, PlaybackDiagnostics.HTTP_STATUS, PlaybackDiagnostics.SUBSONIC_CODE), extras.keySet())
        assertTrue(extras.getBoolean(PlaybackDiagnostics.CLASSIFIED))
        assertEquals(503, extras.getInt(PlaybackDiagnostics.HTTP_STATUS))
        assertEquals(40, extras.getInt(PlaybackDiagnostics.SUBSONIC_CODE))
        assertEquals(setOf(PlaybackDiagnostics.CLASSIFIED), PlaybackDiagnostics.structuredExtrasOf(PlaybackException(null, null, 1000)).keySet())
    }
}
