package com.gesaracino.cithara.ui.login

import android.content.Context
import android.content.Intent
import android.view.MenuInflater
import androidx.appcompat.view.menu.MenuBuilder
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.R
import com.gesaracino.cithara.ui.activity.MainActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf

/** The login activity opens one page; without a page it hands over to the app. */
@RunWith(AndroidJUnit4::class)
class LoginActivityTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()

    @Test
    fun startedWithoutAPageItOpensTheAppAndCloses() {
        // What an old pinned shortcut sends: the view action and no extras.
        val intent = Intent(context, LoginActivity::class.java).setAction(Intent.ACTION_VIEW)
        val controller = Robolectric.buildActivity(LoginActivity::class.java, intent).setup()
        val activity = controller.get()

        assertTrue(activity.isFinishing)
        val next = shadowOf(activity).nextStartedActivity
        assertNotNull(next)
        assertEquals(MainActivity::class.java.name, next.component?.className)
    }

    @Test
    fun startedWithAnUnknownPageItAlsoOpensTheApp() {
        val intent = Intent(context, LoginActivity::class.java).putExtra(LoginActivity.EXTRA_SELECT_FRAGMENT, 0)
        val activity = Robolectric.buildActivity(LoginActivity::class.java, intent).setup().get()

        assertTrue(activity.isFinishing)
        assertEquals(MainActivity::class.java.name, shadowOf(activity).nextStartedActivity.component?.className)
    }

    @Test
    fun everySinglePageStaysOpen() {
        listOf(
            LoginActivity.PERMISSIONS_FRAGMENT,
            LoginActivity.BACKUPS_FRAGMENT,
            LoginActivity.THEMES_FRAGMENT,
            LoginActivity.SERVERS_FRAGMENT,
        ).forEach { page ->
            val intent = Intent(context, LoginActivity::class.java)
                .putExtra("HIDE_TOPAPPBAR_LAYOUT", false)
                .putExtra(LoginActivity.EXTRA_SELECT_FRAGMENT, page)
            assertTrue(LoginActivity.hasPage(intent))

            val activity = Robolectric.buildActivity(LoginActivity::class.java, intent).setup().get()
            assertFalse("page $page", activity.isFinishing)
            assertNull("page $page", shadowOf(activity).nextStartedActivity)
        }
    }

    @Test
    fun noPageMeansNoPage() {
        assertFalse(LoginActivity.hasPage(null))
        assertFalse(LoginActivity.hasPage(Intent()))
    }

    @Test
    fun theOverflowMenuHasNoIntroduction() {
        val menu = MenuBuilder(context)
        MenuInflater(context).inflate(R.menu.login_overflow_menu, menu)
        val ids = (0 until menu.size()).map { menu.getItem(it).itemId }

        assertEquals(listOf(R.id.action_restore_backup, R.id.action_permissions, R.id.action_theme), ids)
    }
}
