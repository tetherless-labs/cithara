package com.gesaracino.cithara.navigation

import android.content.Context
import android.view.ContextThemeWrapper
import android.view.MenuItem
import android.view.View
import android.widget.FrameLayout
import androidx.drawerlayout.widget.DrawerLayout
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentManager
import androidx.navigation.NavController
import androidx.navigation.NavDestination
import androidx.navigation.NavGraph
import androidx.navigation.NavGraphNavigator
import androidx.navigation.NavOptions
import androidx.navigation.Navigator
import androidx.navigation.fragment.NavHostFragment
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.R
import com.gesaracino.cithara.interfaces.ScrollToTop
import com.google.android.material.appbar.AppBarLayout
import com.google.android.material.bottomnavigation.BottomNavigationView
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.navigation.NavigationView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.withSettings
import org.mockito.kotlin.whenever

/**
 * Tapping the tab that is already selected: back to the tab's first screen from a deeper one, to the
 * top of the first screen otherwise. Runs on the JVM with Robolectric, on a real [NavController] over
 * a graph that only records where it is.
 */
@RunWith(AndroidJUnit4::class)
class TabReselectTest {

    @Navigator.Name("recording")
    private class RecordingNavigator : Navigator<NavDestination>() {
        override fun createDestination() = NavDestination(this)

        override fun navigate(
            entries: List<androidx.navigation.NavBackStackEntry>,
            navOptions: NavOptions?,
            navigatorExtras: Extras?
        ) {
            entries.forEach { state.push(it) }
        }

        override fun popBackStack(popUpTo: androidx.navigation.NavBackStackEntry, savedState: Boolean) {
            state.pop(popUpTo, savedState)
        }
    }

    @Test
    fun aReselectOnTheTabsFirstScreenScrollsItToTheTop() {
        val fixture = Fixture()

        fixture.reselect(R.id.homeFragment)

        verify(fixture.scrollable).scrollToTop()
        assertEquals(R.id.homeFragment, fixture.navController.currentDestination?.id)
    }

    @Test
    fun aReselectFromADeeperScreenGoesBackToTheTabsFirstScreenWithoutScrolling() {
        val fixture = Fixture()
        fixture.navController.navigate(R.id.albumPageFragment)

        fixture.reselect(R.id.homeFragment)

        assertEquals(R.id.homeFragment, fixture.navController.currentDestination?.id)
        verify(fixture.scrollable, never()).scrollToTop()
    }

    @Test
    fun theReselectOfAnotherTabStillSelectsItAndTheTabsKeepTheirScreens() {
        val fixture = Fixture()
        fixture.navController.navigate(R.id.albumPageFragment)

        fixture.bottomNavigation.selectedItemId = R.id.libraryFragment
        assertEquals(R.id.libraryFragment, fixture.navController.currentDestination?.id)

        fixture.reselect(R.id.libraryFragment)
        verify(fixture.scrollable).scrollToTop()
        assertEquals(R.id.libraryFragment, fixture.navController.currentDestination?.id)
    }

    @Test
    fun anExpandedPlayerCollapsesOnAReselect() {
        val fixture = Fixture()
        whenever(fixture.sheet.state).thenReturn(BottomSheetBehavior.STATE_EXPANDED)

        fixture.reselect(R.id.homeFragment)

        verify(fixture.sheet).state = BottomSheetBehavior.STATE_COLLAPSED
    }

    @Test
    fun decidePopsFromADeeperScreenAndScrollsOnTheFirstOne() {
        assertSame(
            TabReselect.Action.SCROLL_TO_TOP,
            TabReselect.decide(R.id.homeFragment, R.id.homeFragment)
        )
        assertSame(
            TabReselect.Action.POP_TO_TAB_ROOT,
            TabReselect.decide(R.id.albumPageFragment, R.id.homeFragment)
        )
        assertSame(
            TabReselect.Action.POP_TO_TAB_ROOT,
            TabReselect.decide(R.id.settingsFragment, R.id.libraryFragment)
        )
    }

    @Test
    fun expandAppBarFindsTheToolbarInsideTheScreen() {
        val context = ContextThemeWrapper(ApplicationProvider.getApplicationContext<Context>(), R.style.AppTheme)
        val appBar = AppBarLayout(context)
        val screen = FrameLayout(context).apply { addView(FrameLayout(context).apply { addView(appBar) }) }

        TabReselect.expandAppBar(screen)
        TabReselect.expandAppBar(null)
        TabReselect.expandAppBar(View(context))
    }

    private class Fixture {
        val context: Context =
            ContextThemeWrapper(ApplicationProvider.getApplicationContext<Context>(), R.style.AppTheme)
        val navController = NavController(context)
        val bottomNavigation = BottomNavigationView(context)
        val sheet: BottomSheetBehavior<View> = mock(BottomSheetBehavior::class.java) as BottomSheetBehavior<View>
        val visibleScreen: Fragment =
            mock(Fragment::class.java, withSettings().extraInterfaces(ScrollToTop::class.java))
        val scrollable: ScrollToTop = visibleScreen as ScrollToTop

        init {
            val provider = navController.navigatorProvider
            provider.addNavigator(RecordingNavigator())
            val recording = provider.getNavigator(RecordingNavigator::class.java)
            val graph = NavGraph(provider.getNavigator(NavGraphNavigator::class.java))
            for (id in listOf(R.id.homeFragment, R.id.libraryFragment, R.id.albumPageFragment, R.id.settingsFragment)) {
                graph.addDestination(recording.createDestination().apply { this.id = id })
            }
            graph.setStartDestination(R.id.homeFragment)
            navController.setGraph(graph, null)

            bottomNavigation.inflateMenu(R.menu.bottom_nav_menu)

            val fragmentManager = mock(FragmentManager::class.java)
            whenever(fragmentManager.primaryNavigationFragment).thenReturn(visibleScreen)
            val host = mock(NavHostFragment::class.java)
            whenever(host.childFragmentManager).thenReturn(fragmentManager)

            val helper = NavigationHelper(
                bottomNavigation,
                FrameLayout(context),
                DrawerLayout(context),
                NavigationView(context),
                host,
                navController
            )
            helper.syncWithBottomSheetBehavior(sheet, navController)
        }

        fun reselect(tab: Int) {
            bottomNavigation.selectedItemId = tab
        }
    }
}
