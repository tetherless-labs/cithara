package com.gesaracino.cithara.ui.itemmenu

import android.os.Bundle
import androidx.annotation.IdRes
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentManager
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.navigation.fragment.NavHostFragment

/**
 * The ⋮ at the top of an album, artist or playlist page opens the item's tray: the same bottom sheet as
 * from the item's ⋮ in a list. What the tray can change that the page also shows, such as the heart, is
 * read again when the tray closes.
 */
object PageTray {
    /**
     * Opens the tray destination [tray] with [args] over the page, only while the page is the current
     * destination [page], so a quick second tap does not stack a second tray.
     */
    @JvmStatic
    fun open(fragment: Fragment, @IdRes page: Int, @IdRes tray: Int, args: Bundle) {
        val navController = NavHostFragment.findNavController(fragment)
        if (navController.currentDestination?.id != page) return
        navController.navigate(tray, args)
    }

    /**
     * Runs [onClosed] each time a sheet of [trayClass] shown over [page] closes, for as long as the page's
     * view exists. Call it while the page creates its view.
     */
    @JvmStatic
    fun onClosed(page: Fragment, trayClass: Class<out DialogFragment>, onClosed: Runnable) {
        val manager = page.parentFragmentManager
        val callbacks = object : FragmentManager.FragmentLifecycleCallbacks() {
            override fun onFragmentViewDestroyed(fm: FragmentManager, f: Fragment) {
                if (trayClass.isInstance(f)) onClosed.run()
            }
        }
        manager.registerFragmentLifecycleCallbacks(callbacks, false)
        page.viewLifecycleOwner.lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onDestroy(owner: LifecycleOwner) {
                manager.unregisterFragmentLifecycleCallbacks(callbacks)
            }
        })
    }
}
