package com.gesaracino.cithara.service

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.media3.session.MediaConstants
import androidx.media3.session.SessionError
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CarBrowseMessagesTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test
    fun mixSignIn_isTheSignInErrorWithTheDocumentedCodeTheTextAndTheResolutionExtras() {
        val messages = CarBrowseMessages(context)
        val intent = PendingIntent.getActivity(context, 0, Intent("x"), PendingIntent.FLAG_IMMUTABLE)

        val error = messages.mixSignIn(intent)

        assertEquals(SessionError.ERROR_SESSION_AUTHENTICATION_EXPIRED, error.code)
        assertEquals(context.getString(R.string.aa_sign_in_message), error.message)
        assertEquals(
            context.getString(R.string.aa_open_app_action),
            error.extras.getString(MediaConstants.EXTRAS_KEY_ERROR_RESOLUTION_ACTION_LABEL_COMPAT)
        )
        assertTrue(error.extras.containsKey(MediaConstants.EXTRAS_KEY_ERROR_RESOLUTION_ACTION_INTENT_COMPAT))
    }

    /** The sign-in notice's extras hold the phone's action label and the open-the-app intent, nothing else. */
    @Test
    fun theSignInNoticeExtrasHoldOnlyTheResolutionActionAndNoSensitiveValue() {
        val intent = PendingIntent.getActivity(context, 0, Intent("x"), PendingIntent.FLAG_IMMUTABLE)

        val extras = CarBrowseMessages(context).mixSignIn(intent).extras

        assertEquals(
            setOf(
                MediaConstants.EXTRAS_KEY_ERROR_RESOLUTION_ACTION_LABEL_COMPAT,
                MediaConstants.EXTRAS_KEY_ERROR_RESOLUTION_ACTION_INTENT_COMPAT,
            ),
            extras.keySet()
        )
        for (value in listOf("music.example.invalid", "192.0.2.10", "alice", "t=", "p=", "http")) {
            assertTrue(value, !extras.getString(MediaConstants.EXTRAS_KEY_ERROR_RESOLUTION_ACTION_LABEL_COMPAT)!!.contains(value))
        }
    }
}
