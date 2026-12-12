package com.gesaracino.cithara.navigation

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/** The decision table of the navigation settings; the hidden bar must always leave a way to the menu. */
@RunWith(AndroidJUnit4::class)
class NavigationLayoutPolicyTest {

    private fun layout(navbar: Boolean, drawer: Boolean, button: Boolean) =
        NavigationLayoutPolicy.Layout(navbar, drawer, button)

    @Test
    fun portraitWithDefaultsKeepsTheBarAndLocksTheMenu() {
        assertEquals(layout(true, false, false), NavigationLayoutPolicy.decide(false, false, false))
    }

    @Test
    fun portraitWithTheSideMenuSettingShowsTheMenuButtonAndKeepsTheBar() {
        assertEquals(layout(true, true, true), NavigationLayoutPolicy.decide(false, false, true))
    }

    @Test
    fun portraitWithTheBarHiddenAndTheSideMenuSettingOffStillGivesTheMenu() {
        assertEquals(layout(false, true, true), NavigationLayoutPolicy.decide(false, true, false))
    }

    @Test
    fun portraitWithTheBarHiddenAndTheSideMenuOnGivesTheMenu() {
        assertEquals(layout(false, true, true), NavigationLayoutPolicy.decide(false, true, true))
    }

    @Test
    fun landscapeHasNoBarAndAlwaysTheMenuWhateverTheSettings() {
        for (hide in listOf(false, true)) for (drawer in listOf(false, true)) {
            assertEquals(layout(false, true, true), NavigationLayoutPolicy.decide(true, hide, drawer))
        }
    }

    @Test
    fun noCombinationLeavesNeitherTheBarNorTheMenu() {
        for (landscape in listOf(false, true)) for (hide in listOf(false, true)) for (drawer in listOf(false, true)) {
            val l = NavigationLayoutPolicy.decide(landscape, hide, drawer)
            assertEquals(true, l.navbarVisible || l.drawerUnlocked)
            assertEquals(l.drawerUnlocked, l.showMenuButton)
        }
    }
}
