package com.gesaracino.cithara.ui.login

import android.Manifest
import android.content.Intent
import android.provider.Settings
import android.widget.Button
import androidx.fragment.app.FragmentActivity
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** The Permissions page: no Nearby Wi-Fi devices row, and "Open settings" once the system stops asking. */
@RunWith(AndroidJUnit4::class)
class LoginPermissionFragmentTest {
    private fun host(): Pair<FragmentActivity, LoginPermissionFragment> {
        val activity = Robolectric.buildActivity(FragmentActivity::class.java).setup().get()
        val fragment = LoginPermissionFragment.newInstance(singlePageMode = true)
        activity.supportFragmentManager.beginTransaction().add(android.R.id.content, fragment).commitNow()
        return activity to fragment
    }

    private fun Pair<FragmentActivity, LoginPermissionFragment>.button(id: Int) = first.findViewById<Button>(id)

    @Test
    @Config(sdk = [33])
    fun hasNoNearbyDevicesRow() {
        val page = host()
        assertEquals(0, page.first.resources.getIdentifier("btnRequestNearbyDevices", "id", page.first.packageName))
        assertEquals(0, page.first.resources.getIdentifier("la_perms_nearby_devices_title", "string", page.first.packageName))
        assertNotNull(page.button(R.id.btnRequestNotification))
    }

    @Test
    @Config(sdk = [33])
    fun aRefusalWithoutAPromptOffersOpenSettingsAndTheNextTapOpensThem() {
        val page = host()
        val button = page.button(R.id.btnRequestNotification)
        assertEquals(page.first.getString(R.string.la_perms_status_not_provided), button.text.toString())

        // Robolectric shows no rationale: the system will not ask again.
        page.second.onPermissionResult("android.permission.POST_NOTIFICATIONS", false)
        page.second.onResume()
        assertEquals(page.first.getString(R.string.server_form_test_local_network_settings), button.text.toString())

        button.performClick()
        val started: Intent = shadowOf(page.first).nextStartedActivity
        assertEquals(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, started.action)
        assertEquals("package:" + page.first.packageName, started.data.toString())
    }

    @Test
    @Config(sdk = [33])
    fun aGrantedRowShowsAsGrantedAgainOnResume() {
        val page = host()
        page.second.onPermissionResult("android.permission.POST_NOTIFICATIONS", false)
        page.second.onResume()

        shadowOf(page.first.application).grantPermissions("android.permission.POST_NOTIFICATIONS")
        page.second.onResume()

        assertEquals(android.view.View.GONE, page.button(R.id.btnRequestNotification).visibility)
        assertEquals(android.view.View.VISIBLE, page.first.findViewById<android.view.View>(R.id.tvNotificationProvided).visibility)
    }
}
