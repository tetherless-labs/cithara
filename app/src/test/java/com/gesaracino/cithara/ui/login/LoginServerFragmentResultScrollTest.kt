package com.gesaracino.cithara.ui.login

import android.graphics.Rect
import android.os.Looper
import android.view.View
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.ScrollView
import androidx.fragment.app.FragmentActivity
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.R
import com.gesaracino.cithara.testutil.subsonic.FixtureDispatcher
import com.gesaracino.cithara.testutil.subsonic.SpecRequirement
import com.gesaracino.cithara.testutil.subsonic.SubsonicClientRule
import mockwebserver3.MockWebServer
import okhttp3.ExperimentalOkHttpApi
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.net.InetAddress
import java.util.concurrent.TimeUnit

/**
 * The server form shows the result of "Test connection" where it can be seen: the keyboard is asked to hide when the
 * button is tapped, and when a result is shown the form scrolls so that the whole result box is in view (it shows below
 * the button, and the form is often scrolled to the field that was typed in; a long hint makes the box taller). On
 * API 24 a view outside the screen is not in the accessibility tree, so a result out of sight is a result nobody reads.
 */
@OptIn(ExperimentalOkHttpApi::class) // mockwebserver3 is experimental in OkHttp 5.0.0-alpha.14
@RunWith(AndroidJUnit4::class)
@Config(sdk = [33])
@SpecRequirement("OS-AUTH-003")
class LoginServerFragmentResultScrollTest {
    private val mock = MockWebServer()

    @get:Rule
    val subsonic = SubsonicClientRule.forMockServer(mock, password = "a test password", serverId = "scroll-form")

    private lateinit var activity: FragmentActivity
    private lateinit var form: LoginServerFragment

    @Before
    fun startServerAndForm() {
        mock.start(InetAddress.getByName("127.0.0.1"), 0)
        val controller = Robolectric.buildActivity(FragmentActivity::class.java)
        controller.get().setTheme(R.style.AppTheme)
        activity = controller.setup().get()
        form = LoginServerFragment.newInstance()
        activity.supportFragmentManager.beginTransaction().add(android.R.id.content, form).commitNow()
        mock.dispatcher = FixtureDispatcher().add("lms", "3.82.0", "ping", "quirk-account-password-token")
    }

    @After
    fun stopServer() {
        mock.shutdown()
    }

    private fun <T : View> view(id: Int): T = form.requireView().findViewById(id)

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun fillTheForm() {
        view<EditText>(R.id.server_public_url_field).setText(subsonic.server().address)
        view<EditText>(R.id.server_user_field).setText(subsonic.user)
        view<EditText>(R.id.server_password_field).setText(subsonic.password)
        idle()
    }

    private fun waitForResult(): View {
        val result = view<View>(R.id.server_test_result)
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (result.visibility != View.VISIBLE && System.nanoTime() < end) {
            idle()
            Thread.sleep(20)
        }
        assertEquals("the test result did not appear", View.VISIBLE, result.visibility)
        idle()
        return result
    }

    /** The box's bounds in the scroll container's content, against what the container shows now. */
    private fun assertInView(scroll: ScrollView, box: View) {
        val bounds = Rect(0, 0, box.width, box.height)
        scroll.offsetDescendantRectToMyCoords(box, bounds)
        assertTrue("the result box was not laid out", box.height > 0)
        val visibleTop = scroll.scrollY + scroll.paddingTop
        val visibleBottom = scroll.scrollY + scroll.height - scroll.paddingBottom
        assertTrue("the box starts above what is shown ($bounds, shown $visibleTop..$visibleBottom)", bounds.top >= visibleTop)
        assertTrue("the box ends below what is shown ($bounds, shown $visibleTop..$visibleBottom)", bounds.bottom <= visibleBottom)
    }

    @Test
    fun theResultBoxIsScrolledIntoViewWhenTheFormWasScrolledUp() {
        fillTheForm()
        val scroll = view<ScrollView>(R.id.scrollable)
        // The form is taller than the screen, or there is nothing to scroll and the case proves nothing
        assertTrue("the form does not need scrolling", scroll.getChildAt(0).height > scroll.height)
        scroll.scrollTo(0, 0)
        idle()

        view<View>(R.id.server_test_button).performClick()
        val box = waitForResult()

        assertTrue("the form did not scroll to the result", scroll.scrollY > 0)
        assertInView(scroll, box)
    }

    @Test
    fun aSecondResultIsBroughtIntoViewToo() {
        fillTheForm()
        val scroll = view<ScrollView>(R.id.scrollable)
        view<View>(R.id.server_test_button).performClick()
        waitForResult()

        // Back to the top (the user scrolled), then "Test again": the box is shown again
        scroll.scrollTo(0, 0)
        idle()
        view<View>(R.id.server_test_button).performClick()
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        // The result box stays visible between the tests; the scroll follows the new result
        while (scroll.scrollY == 0 && System.nanoTime() < end) {
            idle()
            Thread.sleep(20)
        }
        idle()
        assertInView(scroll, view(R.id.server_test_result))
    }

    @Test
    fun tappingTestConnectionAsksTheKeyboardToHide() {
        fillTheForm()
        val manager = activity.getSystemService(InputMethodManager::class.java)
        val field = view<EditText>(R.id.server_user_field)
        field.requestFocus()
        manager.showSoftInput(field, 0)
        assertTrue("the keyboard was not shown for the case", shadowOf(manager).isSoftInputVisible)

        view<View>(R.id.server_test_button).performClick()

        assertFalse("the keyboard is still shown after the tap", shadowOf(manager).isSoftInputVisible)
        waitForResult()
    }
}
