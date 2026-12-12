package com.gesaracino.cithara.ui.dialog

import android.content.DialogInterface
import android.os.Looper
import androidx.appcompat.app.AppCompatActivity
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.Fragment
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.R
import com.gesaracino.cithara.util.Preferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf

/**
 * REM-011 (F-036): Back, a tap outside and Cancel all turn the switch off and tell the settings page
 * through a fragment result, also after the dialog was recreated by a rotation (no callback to lose).
 */
@RunWith(AndroidJUnit4::class)
class StarredSyncDialogCancelTest {

    class Host : AppCompatActivity() {
        override fun onCreate(savedInstanceState: android.os.Bundle?) {
            setTheme(R.style.AppTheme)
            super.onCreate(savedInstanceState)
        }
    }

    /** Stands for the settings page: it listens on its child manager, where the dialogs are shown. */
    class Page : Fragment()

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private data class Case(val dialog: () -> DialogFragment, val key: String, val isOn: () -> Boolean, val turnOn: () -> Unit)

    private val cases = listOf(
        Case({ StarredSyncDialog() }, StarredSyncDialog.REQUEST_KEY, { Preferences.isStarredSyncEnabled() }, { Preferences.setStarredSyncEnabled(true) }),
        Case({ StarredAlbumSyncDialog() }, StarredAlbumSyncDialog.REQUEST_KEY, { Preferences.isStarredAlbumsSyncEnabled() }, { Preferences.setStarredAlbumsSyncEnabled(true) }),
        Case({ StarredArtistSyncDialog() }, StarredArtistSyncDialog.REQUEST_KEY, { Preferences.isStarredArtistsSyncEnabled() }, { Preferences.setStarredArtistsSyncEnabled(true) }),
    )

    private fun cancelWith(dismissWay: (DialogFragment) -> Unit, recreate: Boolean) {
        for (case in cases) {
            case.turnOn()
            var controller = Robolectric.buildActivity(Host::class.java).create().start().resume()
            var activity = controller.get()
            val page = Page()
            activity.supportFragmentManager.beginTransaction().add(page, "page").commitNow()
            var results = 0
            fun listen(a: AppCompatActivity) {
                a.supportFragmentManager.findFragmentByTag("page")!!.childFragmentManager
                    .setFragmentResultListener(case.key, a) { _, _ -> results++ }
            }
            listen(activity)
            case.dialog().show(page.childFragmentManager, "dlg")
            idle()

            if (recreate) {
                // A rotation: the dialog comes back through its no-arg constructor, with no callback.
                controller.recreate()
                idle()
                activity = controller.get()
                // The restored page listens again, as SettingsContainerFragment.onCreate does.
                listen(activity)
            }

            val shown = activity.supportFragmentManager.findFragmentByTag("page")!!.childFragmentManager.findFragmentByTag("dlg") as DialogFragment
            dismissWay(shown)
            idle()

            assertFalse("${case.key}: the switch is off in storage", case.isOn())
            assertEquals("${case.key}: the page is told once", 1, results)
        }
    }

    @Test
    fun backOrATapOutsideTurnsTheSwitchOffAndTellsThePage() =
        cancelWith({ it.dialog!!.cancel() }, recreate = false)

    @Test
    fun theCancelButtonTurnsTheSwitchOffAndTellsThePage() =
        cancelWith({ (it.dialog as androidx.appcompat.app.AlertDialog).getButton(DialogInterface.BUTTON_NEUTRAL).performClick() }, recreate = false)

    @Test
    fun cancelStillWorksOnADialogRecreatedWithTheNoArgConstructor() =
        cancelWith({ (it.dialog as androidx.appcompat.app.AlertDialog).getButton(DialogInterface.BUTTON_NEUTRAL).performClick() }, recreate = true)

    @Test
    fun continueKeepsTheSwitchOnAndSendsNoResult() {
        val case = cases[0]
        case.turnOn()
        val activity = Robolectric.buildActivity(Host::class.java).create().start().resume().get()
        val page = Page()
        activity.supportFragmentManager.beginTransaction().add(page, "page").commitNow()
        var results = 0
        page.childFragmentManager.setFragmentResultListener(case.key, activity) { _, _ -> results++ }
        case.dialog().show(page.childFragmentManager, "dlg")
        idle()
        val dialog = (page.childFragmentManager.findFragmentByTag("dlg") as DialogFragment).dialog as androidx.appcompat.app.AlertDialog
        dialog.getButton(DialogInterface.BUTTON_NEGATIVE).performClick()
        idle()
        assertTrue(case.isOn())
        assertEquals(0, results)
    }
}
