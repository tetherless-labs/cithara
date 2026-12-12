package com.gesaracino.cithara.util

import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

@RunWith(AndroidJUnit4::class)
class TrialEndedNoticeTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private val manager get() = context.getSystemService(NotificationManager::class.java)

    @Test
    fun decisionPostsOnlyWhenLockedOutOfFrontAndAllowed() {
        for (locked in listOf(true, false)) for (front in listOf(true, false)) for (granted in listOf(true, false)) {
            val expected = locked && !front && granted
            assertEquals("$locked $front $granted", expected, shouldPostTrialEndedNotice(locked, front, granted))
        }
    }

    @Test
    fun postBuildsTheNoticeWithTextsChannelAndOpenIntent() {
        TrialEndedNotice.post(context)

        val posted = shadowOf(manager).getNotification(TrialEndedNotice.NOTIFICATION_ID)
        assertNotNull(posted)
        assertEquals(TrialEndedNotice.CHANNEL_ID, posted.channelId)
        assertEquals("Cithara is locked", posted.extras.getString("android.title"))
        assertEquals(
            "Your 7-day trial has ended. Open Cithara to unlock playback and downloads.",
            posted.extras.getCharSequence("android.text").toString(),
        )
        assertTrue(posted.flags and android.app.Notification.FLAG_AUTO_CANCEL != 0)
        val intent: Intent = shadowOf(posted.contentIntent).savedIntent
        assertEquals(context.packageName, intent.component?.packageName ?: intent.`package`)
        assertNotNull(manager.getNotificationChannel(TrialEndedNotice.CHANNEL_ID))
    }

    @Test
    fun repeatedRefusalsUpdateOneNoticeAndCancelRemovesIt() {
        TrialEndedNotice.post(context)
        TrialEndedNotice.post(context)
        assertEquals(1, shadowOf(manager).size())

        TrialEndedNotice.cancel(context)
        assertNull(shadowOf(manager).getNotification(TrialEndedNotice.NOTIFICATION_ID))
        assertFalse(shadowOf(manager).allNotifications.any())
    }
}
