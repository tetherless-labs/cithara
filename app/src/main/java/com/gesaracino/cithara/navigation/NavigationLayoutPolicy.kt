package com.gesaracino.cithara.navigation

/**
 * What the main screens show to move around, from the orientation and the two navigation settings
 * ("Side menu in portrait", "Hide the bottom bar in portrait").
 *
 * One rule keeps the user from being stranded: when the bottom bar is hidden in portrait, the side
 * menu and its button are always there, whatever the side menu setting says. Without it, Search,
 * Library and Downloads could not be reached at all.
 */
object NavigationLayoutPolicy {

    data class Layout(
        /** The bottom bar is on screen. */
        val navbarVisible: Boolean,
        /** The side menu can be opened (edge swipe or button). */
        val drawerUnlocked: Boolean,
        /** The toolbar shows the menu (hamburger) button. */
        val showMenuButton: Boolean
    )

    @JvmStatic
    fun decide(isLandscape: Boolean, hideNavbarOnPortrait: Boolean, drawerOnPortrait: Boolean): Layout {
        // Landscape never has the bottom bar; the side menu replaces it.
        if (isLandscape) return Layout(navbarVisible = false, drawerUnlocked = true, showMenuButton = true)

        val drawer = drawerOnPortrait || hideNavbarOnPortrait
        return Layout(navbarVisible = !hideNavbarOnPortrait, drawerUnlocked = drawer, showMenuButton = drawer)
    }
}
