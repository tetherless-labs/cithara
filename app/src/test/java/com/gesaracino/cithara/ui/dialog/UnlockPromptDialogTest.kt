package com.gesaracino.cithara.ui.dialog

import android.os.Looper
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf

/** F-071: the unlock prompt is a fragment, so it is one at a time and it survives a rotation. */
@RunWith(AndroidJUnit4::class)
class UnlockPromptDialogTest {
    class Host : AppCompatActivity() {
        override fun onCreate(savedInstanceState: android.os.Bundle?) {
            setTheme(R.style.AppTheme)
            super.onCreate(savedInstanceState)
        }
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun prompts(activity: AppCompatActivity) =
        activity.supportFragmentManager.fragments.filterIsInstance<UnlockPromptDialog>()

    @Test
    fun manyRequestsShowOnePromptWithTheTextsAndButtons() {
        val activity = Robolectric.buildActivity(Host::class.java).create().start().resume().get()
        repeat(3) { UnlockPromptDialog.show(activity) }
        idle()

        assertNotNull(activity.supportFragmentManager.findFragmentByTag(UnlockPromptDialog.TAG))
        assertEquals(1, prompts(activity).size)
        val dialog = prompts(activity).single().dialog as AlertDialog
        assertTrue(dialog.isShowing)
        assertEquals(activity.getString(R.string.unlock_prompt_unlock), dialog.getButton(AlertDialog.BUTTON_POSITIVE).text.toString())
        assertEquals(activity.getString(R.string.unlock_prompt_not_now), dialog.getButton(AlertDialog.BUTTON_NEGATIVE).text.toString())
    }

    @Test
    fun itSurvivesARecreationAndIsStillOne() {
        val controller = Robolectric.buildActivity(Host::class.java).create().start().resume()
        UnlockPromptDialog.show(controller.get())
        idle()

        controller.recreate()
        idle()
        UnlockPromptDialog.show(controller.get())
        idle()

        assertEquals("the restored prompt is the only one", 1, prompts(controller.get()).size)
        assertTrue((prompts(controller.get()).single().dialog as AlertDialog).isShowing)
    }

    @Test
    fun notNowClosesItAndItCanBeAskedAgain() {
        val activity = Robolectric.buildActivity(Host::class.java).create().start().resume().get()
        UnlockPromptDialog.show(activity)
        idle()
        (prompts(activity).single().dialog as AlertDialog).getButton(AlertDialog.BUTTON_NEGATIVE).performClick()
        idle()
        assertTrue(prompts(activity).isEmpty())

        UnlockPromptDialog.show(activity)
        idle()
        assertEquals(1, prompts(activity).size)
    }
}
