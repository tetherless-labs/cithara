package com.gesaracino.cithara.ui.login

import android.os.Looper
import android.widget.EditText
import androidx.fragment.app.FragmentActivity
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.R
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** BKP-1: the form of a server that has no password (one restored from a backup) opens with the cursor in the password field. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [33])
class LoginServerFragmentFocusTest {

    private fun open(focusPassword: Boolean): EditText {
        val controller = Robolectric.buildActivity(FragmentActivity::class.java)
        controller.get().setTheme(R.style.AppTheme)
        val activity = controller.setup().get()
        val form = LoginServerFragment.newInstance(focusPassword = focusPassword)
        activity.supportFragmentManager.beginTransaction().add(android.R.id.content, form).commitNow()
        shadowOf(Looper.getMainLooper()).idle()
        return form.requireView().findViewById(R.id.server_password_field)
    }

    @Test
    fun theFormOpensOnThePasswordWhenAskedTo() {
        assertTrue(open(focusPassword = true).hasFocus())
    }

    @Test
    fun theFormOpensAsBeforeOtherwise() {
        assertFalse(open(focusPassword = false).hasFocus())
    }
}
