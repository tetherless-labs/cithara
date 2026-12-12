package com.gesaracino.cithara.ui.feedback

import android.Manifest
import android.app.Activity
import android.content.Context
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.App
import com.gesaracino.cithara.util.Preferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** The notification permission is asked once, for a download, on Android 13 and later. */
@RunWith(AndroidJUnit4::class)
class NotificationPermissionTest {
    @Before
    fun freshPreferences() {
        App.getInstance().preferences.edit().remove(Preferences.NOTIFICATION_PERMISSION_ASKED).commit()
    }

    private fun activity(): Activity = Robolectric.buildActivity(Activity::class.java).setup().get()

    @Test
    fun asksOnlyOnAndroid13AndLaterWhenMissingAndNeverAsked() {
        assertFalse(NotificationPermission.shouldAsk(24, false, false))
        assertFalse(NotificationPermission.shouldAsk(32, false, false))
        assertTrue(NotificationPermission.shouldAsk(33, false, false))
        assertTrue(NotificationPermission.shouldAsk(37, false, false))
    }

    @Test
    fun neverWhenGrantedOrAlreadyAsked() {
        assertFalse(NotificationPermission.shouldAsk(33, true, false))
        assertFalse(NotificationPermission.shouldAsk(37, true, true))
        assertFalse(NotificationPermission.shouldAsk(33, false, true))
        assertFalse(NotificationPermission.shouldAsk(37, false, true))
    }

    @Test
    fun theRequestCodeIsNotTheLocalNetworkOne() {
        assertFalse(NotificationPermission.REQUEST_CODE == 101)
    }

    @Test
    @Config(sdk = [33])
    fun asksOnceAndRemembersIt() {
        val activity = activity()

        NotificationPermission.maybeAskForDownloads(activity)

        assertEquals(Manifest.permission.POST_NOTIFICATIONS, shadowOf(activity).lastRequestedPermission.requestedPermissions.single())
        assertEquals(NotificationPermission.REQUEST_CODE, shadowOf(activity).lastRequestedPermission.requestCode)
        assertTrue(Preferences.isNotificationPermissionAsked())

        // The second download, even from another screen, does not ask again.
        val other = activity()
        NotificationPermission.maybeAskForDownloads(other)
        assertNull(shadowOf(other).lastRequestedPermission)
    }

    @Test
    @Config(sdk = [33])
    fun anAutomaticDownloadPathNeverAsksBecauseOnlyTheHelperAsks() {
        val activity = activity()

        ActionFeedback.downloading(activity, 0)

        assertNull(shadowOf(activity).lastRequestedPermission)
        assertFalse(Preferences.isNotificationPermissionAsked())
    }

    @Test
    @Config(sdk = [33])
    fun aDownloadThatQueuedSongsAsks() {
        val activity = activity()
        // Fixed answers, so the test does not build the process-wide network state.
        val realOffline = ActionFeedback.downloadOfflineSource
        val realWifiOnly = ActionFeedback.downloadWifiOnlySource
        val realMetered = ActionFeedback.downloadMeteredSource
        val realSignIn = ActionFeedback.downloadSignInSource
        val realConnected = ActionFeedback.downloadDeviceConnectedSource
        try {
            ActionFeedback.downloadOfflineSource = java.util.function.BooleanSupplier { false }
            ActionFeedback.downloadWifiOnlySource = java.util.function.BooleanSupplier { false }
            ActionFeedback.downloadMeteredSource = java.util.function.BooleanSupplier { false }
            ActionFeedback.downloadSignInSource = java.util.function.BooleanSupplier { false }
            ActionFeedback.downloadDeviceConnectedSource = java.util.function.BooleanSupplier { true }
            ActionFeedback.downloading(activity, 3)
        } finally {
            ActionFeedback.downloadOfflineSource = realOffline
            ActionFeedback.downloadWifiOnlySource = realWifiOnly
            ActionFeedback.downloadMeteredSource = realMetered
            ActionFeedback.downloadSignInSource = realSignIn
            ActionFeedback.downloadDeviceConnectedSource = realConnected
        }

        assertEquals(Manifest.permission.POST_NOTIFICATIONS, shadowOf(activity).lastRequestedPermission.requestedPermissions.single())
        assertTrue(Preferences.isNotificationPermissionAsked())
    }

    @Test
    @Config(sdk = [33])
    fun doesNotAskWhenAlreadyGranted() {
        val activity = activity()
        shadowOf(ApplicationProvider.getApplicationContext<Context>() as android.app.Application)
            .grantPermissions(Manifest.permission.POST_NOTIFICATIONS)

        NotificationPermission.maybeAskForDownloads(activity)

        assertNull(shadowOf(activity).lastRequestedPermission)
        assertFalse(Preferences.isNotificationPermissionAsked())
    }

    @Test
    @Config(sdk = [33])
    fun aClosingActivityNeitherAsksNorUsesUpTheRequest() {
        val activity = activity()
        activity.finish()

        NotificationPermission.maybeAskForDownloads(activity)
        NotificationPermission.maybeAskForDownloads(null)

        assertNull(shadowOf(activity).lastRequestedPermission)
        assertFalse(Preferences.isNotificationPermissionAsked())
    }

    @Test
    @Config(sdk = [33])
    fun aCallbackThreadAsksOnTheMainThread() {
        val activity = activity()
        val thread = Thread { NotificationPermission.maybeAskForDownloads(activity) }
        thread.start()
        thread.join()
        assertNull(shadowOf(activity).lastRequestedPermission)

        shadowOf(Looper.getMainLooper()).idle()

        assertEquals(NotificationPermission.REQUEST_CODE, shadowOf(activity).lastRequestedPermission.requestCode)
    }

    @Test
    @Config(sdk = [32])
    fun neverAsksBeforeAndroid13() {
        val activity = activity()

        NotificationPermission.maybeAskForDownloads(activity)

        assertNull(shadowOf(activity).lastRequestedPermission)
        assertFalse(Preferences.isNotificationPermissionAsked())
    }

    @Test
    @Config(sdk = [24])
    fun neverAsksOnApi24() {
        val activity = activity()

        NotificationPermission.maybeAskForDownloads(activity)

        assertNull(shadowOf(activity).lastRequestedPermission)
        assertFalse(Preferences.isNotificationPermissionAsked())
    }
}
