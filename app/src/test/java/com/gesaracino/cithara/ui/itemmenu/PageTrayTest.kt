package com.gesaracino.cithara.ui.itemmenu

import android.os.Bundle
import android.os.Looper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentActivity
import androidx.navigation.createGraph
import androidx.navigation.fragment.NavHostFragment
import androidx.navigation.fragment.dialog
import androidx.navigation.fragment.fragment
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf

/**
 * A page's ⋮ opens its tray once, however quickly it is tapped again, and the page hears when that tray
 * closes, only that tray, and only while the page has a view. Run with a real NavHostFragment.
 */
@RunWith(AndroidJUnit4::class)
class PageTrayTest {
    class Page : Fragment() {
        override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View =
            FrameLayout(inflater.context)
    }

    class Elsewhere : Fragment() {
        override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View =
            FrameLayout(inflater.context)
    }

    class Tray : DialogFragment() {
        override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View =
            FrameLayout(inflater.context)
    }

    class OtherSheet : DialogFragment() {
        override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View =
            FrameLayout(inflater.context)
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun host(): NavHostFragment {
        val activity = Robolectric.buildActivity(FragmentActivity::class.java).setup().get()
        val navHost = NavHostFragment()
        activity.supportFragmentManager.beginTransaction()
            .add(android.R.id.content, navHost)
            .setPrimaryNavigationFragment(navHost)
            .commitNow()
        @Suppress("DEPRECATION")
        navHost.navController.graph = navHost.navController.createGraph(GRAPH, PAGE) {
            fragment<Page>(PAGE)
            fragment<Elsewhere>(ELSEWHERE)
            dialog<Tray>(TRAY)
            dialog<OtherSheet>(OTHER_SHEET)
        }
        idle()
        return navHost
    }

    private fun page(navHost: NavHostFragment) = navHost.childFragmentManager.primaryNavigationFragment as Page

    private fun trays(navHost: NavHostFragment) = navHost.childFragmentManager.fragments.count { it is Tray }

    @Test
    fun aSecondTapWhileTheTrayIsOpenDoesNotOpenAnother() {
        val navHost = host()
        val page = page(navHost)

        PageTray.open(page, PAGE, TRAY, Bundle())
        idle()
        PageTray.open(page, PAGE, TRAY, Bundle())
        idle()

        assertEquals(TRAY, navHost.navController.currentDestination?.id)
        assertEquals(1, trays(navHost))
        navHost.navController.popBackStack()
        idle()
        assertEquals(PAGE, navHost.navController.currentDestination?.id)
    }

    @Test
    fun thePageHearsWhenItsTrayClosesAndNotOtherSheets() {
        val navHost = host()
        val page = page(navHost)
        var closed = 0
        PageTray.onClosed(page, Tray::class.java) { closed++ }

        PageTray.open(page, PAGE, TRAY, Bundle())
        idle()
        assertEquals(0, closed)
        navHost.navController.popBackStack()
        idle()
        assertEquals(1, closed)

        navHost.navController.navigate(OTHER_SHEET)
        idle()
        navHost.navController.popBackStack()
        idle()
        assertEquals(1, closed)

        PageTray.open(page, PAGE, TRAY, Bundle())
        idle()
        navHost.navController.popBackStack()
        idle()
        assertEquals(2, closed)
    }

    @Test
    fun aPageWithoutItsViewHearsNothing() {
        val navHost = host()
        val page = page(navHost)
        var closed = 0
        PageTray.onClosed(page, Tray::class.java) { closed++ }

        navHost.navController.navigate(ELSEWHERE)
        idle()
        assertEquals(null, page.view)
        Tray().show(navHost.childFragmentManager, null)
        idle()
        navHost.childFragmentManager.fragments.filterIsInstance<Tray>().single().dismiss()
        idle()

        assertEquals(0, closed)
    }

    private companion object {
        const val GRAPH = 1000
        const val PAGE = 1001
        const val ELSEWHERE = 1002
        const val TRAY = 1003
        const val OTHER_SHEET = 1004
    }
}
