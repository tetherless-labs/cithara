package com.gesaracino.cithara.ui.dialog

import android.os.Looper
import android.view.View
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.fragment.app.FragmentManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.R
import com.gesaracino.cithara.core.network.NetworkSnapshot
import com.gesaracino.cithara.core.network.NetworkTransport
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config

/**
 * OUX-4.03 (CON-17), user decision Q5: the launch notice for "Mobile data notice" says
 * "You're not on Wi-Fi. Streaming will use mobile data." with one OK button, is shown under a tag so that
 * one instance exists (also after the activity is recreated), and reads the transport from the
 * connectivity snapshot. The setting still decides whether it shows.
 */
@RunWith(AndroidJUnit4::class)
class ConnectionAlertDialogTest {

    private fun snapshot(transport: NetworkTransport) = NetworkSnapshot(
        networkHandle = 1L, transport = transport, validated = true, captivePortal = false, metered = true,
    )

    /** An activity that sets the app theme every time it is created, as `MainActivity` does (a recreation too). */
    class Host : AppCompatActivity() {
        override fun onCreate(savedInstanceState: android.os.Bundle?) {
            setTheme(R.style.AppTheme)
            super.onCreate(savedInstanceState)
        }
    }

    private fun host(): ActivityController<Host> =
        Robolectric.buildActivity(Host::class.java).create().start().resume()

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun notices(manager: FragmentManager) = manager.fragments.filterIsInstance<ConnectionAlertDialog>()

    private fun show(activity: AppCompatActivity, setting: Boolean, snapshot: NetworkSnapshot?, firstStart: Boolean) {
        ConnectionAlertDialog.showIfNeeded(activity.supportFragmentManager, setting, snapshot, firstStart)
        idle()
    }

    @Test
    fun onMobileDataItShowsOneNoticeWithTheTextAndASingleOkButton() {
        val activity = host().get()
        show(activity, setting = true, snapshot = snapshot(NetworkTransport.CELLULAR), firstStart = true)

        val fragment = activity.supportFragmentManager.findFragmentByTag(ConnectionAlertDialog.TAG)
        assertNotNull("the notice is shown under its tag", fragment)
        val dialog = (fragment as ConnectionAlertDialog).dialog as AlertDialog
        assertEquals("You're not on Wi-Fi. Streaming will use mobile data.", messageOf(dialog))
        val ok = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
        assertEquals(View.VISIBLE, ok.visibility)
        assertEquals("OK", ok.text.toString())
        assertEquals("no Cancel", View.GONE, dialog.getButton(AlertDialog.BUTTON_NEGATIVE).visibility)
        assertEquals("no data-saver button", View.GONE, dialog.getButton(AlertDialog.BUTTON_NEUTRAL).visibility)

        ok.performClick()
        idle()
        assertTrue("OK closes it", notices(activity.supportFragmentManager).isEmpty())
    }

    @Test
    @Config(qualifiers = "it")
    fun inItalianToo() {
        val activity = host().get()
        show(activity, setting = true, snapshot = snapshot(NetworkTransport.CELLULAR), firstStart = true)

        val dialog = (activity.supportFragmentManager.findFragmentByTag(ConnectionAlertDialog.TAG) as ConnectionAlertDialog)
            .dialog as AlertDialog
        assertEquals("Non sei connesso al Wi-Fi. Lo streaming userà i dati mobili.", messageOf(dialog))
        assertEquals("OK", dialog.getButton(AlertDialog.BUTTON_POSITIVE).text.toString())
    }

    @Test
    fun recreatingTheActivityLeavesExactlyOneNotice() {
        val controller = host()
        show(controller.get(), setting = true, snapshot = snapshot(NetworkTransport.CELLULAR), firstStart = true)
        assertEquals(1, notices(controller.get().supportFragmentManager).size)

        controller.recreate()
        idle()
        val recreated = controller.get()
        // MainActivity asks again in onCreate, with firstStart false for a restored state: nothing is added.
        show(recreated, setting = true, snapshot = snapshot(NetworkTransport.CELLULAR), firstStart = false)
        assertEquals("the restored notice is the only one", 1, notices(recreated.supportFragmentManager).size)
        // Even if the caller said "first start", the tag finds the restored one.
        show(recreated, setting = true, snapshot = snapshot(NetworkTransport.CELLULAR), firstStart = true)
        assertEquals("asking twice shows one", 1, notices(recreated.supportFragmentManager).size)
    }

    @Test
    fun aDismissedNoticeIsNotShownAgainByARecreation() {
        val controller = host()
        show(controller.get(), setting = true, snapshot = snapshot(NetworkTransport.CELLULAR), firstStart = true)
        val dialog = (notices(controller.get().supportFragmentManager).single().dialog as AlertDialog)
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
        idle()

        controller.recreate()
        idle()
        show(controller.get(), setting = true, snapshot = snapshot(NetworkTransport.CELLULAR), firstStart = false)
        assertTrue(notices(controller.get().supportFragmentManager).isEmpty())
    }

    @Test
    fun itShowsNothingWithoutTheSettingOrWithoutMobileData() {
        val activity = host().get()
        val manager = activity.supportFragmentManager
        show(activity, setting = false, snapshot = snapshot(NetworkTransport.CELLULAR), firstStart = true)
        show(activity, setting = true, snapshot = snapshot(NetworkTransport.WIFI), firstStart = true)
        show(activity, setting = true, snapshot = snapshot(NetworkTransport.ETHERNET), firstStart = true)
        show(activity, setting = true, snapshot = snapshot(NetworkTransport.OTHER), firstStart = true)
        show(activity, setting = true, snapshot = null, firstStart = true)
        assertTrue(notices(manager).isEmpty())
        assertNull(manager.findFragmentByTag(ConnectionAlertDialog.TAG))
    }

    /** The message of the dialog: its content view's only text. */
    private fun messageOf(dialog: AlertDialog): String {
        val texts = mutableListOf<String>()
        fun walk(view: View) {
            if (view is android.widget.TextView && view !is android.widget.Button && view.text.isNotEmpty()) texts += view.text.toString()
            if (view is android.view.ViewGroup) for (i in 0 until view.childCount) walk(view.getChildAt(i))
        }
        walk(dialog.window!!.decorView)
        return texts.single()
    }
}
