package com.gesaracino.cithara.ui.navigation

import android.content.Context
import android.view.View
import android.view.ViewGroup
import androidx.core.view.ViewGroupCompat
import androidx.core.view.animation.PathInterpolatorCompat
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentManager
import androidx.navigation.fragment.FragmentNavigator
import androidx.navigation.fragment.NavHostFragment
import androidx.transition.Transition
import com.gesaracino.cithara.R
import com.gesaracino.cithara.util.MotionPreference
import com.google.android.material.color.MaterialColors
import com.google.android.material.transition.MaterialFadeThrough
import com.google.android.material.transition.MaterialSharedAxis
import com.google.android.material.transition.ScaleProvider
import java.util.WeakHashMap

/**
 * The motion between screens, decided in one place.
 *
 * - Opening a screen from another one, and going back, is a shared axis on X: the old screen
 *   slides 30 dp to the left and fades out while the new one comes in from 30 dp on the right
 *   fading in; Back does the opposite. 250 ms.
 * - Switching the bottom bar tab is a fade through: the old tab fades out, the new one fades in
 *   growing from 92 % to 100 %. 200 ms. No sideways motion between tabs.
 * - With animations off ([MotionPreference]) nothing moves: every screen is an instant cut.
 *
 * Nobody sets a fragment transition by hand. [callbacks] is registered once on the activity's
 * fragment manager and gives every screen of the navigation graph its four transitions when it is
 * created, so a new screen cannot forget it; the graph is checked against [kindOf] by a test, so
 * a new destination has to be classified too. Moments that must not move (login to home, the
 * first screen at start) and the tab switch announce themselves with [prepareCut] and
 * [prepareTabSwitch] just before they navigate. Dialogs and bottom sheets are dialog
 * destinations and are left alone, and the player sheet is not a destination at all.
 */
object ScreenTransitions {
    const val SHARED_AXIS_DURATION_MS = 250L
    const val FADE_THROUGH_DURATION_MS = 200L

    /** The tab that comes in grows from this scale to 1. */
    const val FADE_THROUGH_START_SCALE = 0.92f

    /** The kind of screen a navigation destination is. */
    enum class Kind {
        /** A bottom bar tab: Home, Search, Library, Downloads. */
        TAB,

        /** Any screen opened from another one. */
        DETAIL,

        /** Start and login screens: they never move. */
        UNANIMATED,
    }

    /** How a screen arrives. */
    enum class Mode {
        /** Forward and back inside the app: shared axis. */
        NORMAL,

        /** Chosen from the bottom bar: fade through. */
        TAB_SWITCH,

        /** The screen appears without motion, and the one it replaces leaves without motion. */
        CUT,
    }

    /** The four transitions of a screen; null is no motion. */
    class Transitions(
        val enter: Transition?,
        val exit: Transition?,
        val reenter: Transition?,
        val ret: Transition?,
    ) {
        internal fun applyTo(fragment: Fragment) {
            fragment.enterTransition = enter
            fragment.exitTransition = exit
            fragment.reenterTransition = reenter
            fragment.returnTransition = ret
        }
    }

    // The navigation graph's destinations, one entry each. A test reads nav_graph.xml and fails on a
    // fragment that is not listed here.
    private val kinds: Map<Int, Kind> = mapOf(
        R.id.homeFragment to Kind.TAB,
        R.id.searchFragment to Kind.TAB,
        R.id.libraryFragment to Kind.TAB,
        R.id.downloadFragment to Kind.TAB,
        R.id.settingsFragment to Kind.DETAIL,
        R.id.filterFragment to Kind.DETAIL,
        R.id.artistCatalogueFragment to Kind.DETAIL,
        R.id.albumCatalogueFragment to Kind.DETAIL,
        R.id.genreCatalogueFragment to Kind.DETAIL,
        R.id.playlistCatalogueFragment to Kind.DETAIL,
        R.id.artistPageFragment to Kind.DETAIL,
        R.id.albumPageFragment to Kind.DETAIL,
        R.id.songListPageFragment to Kind.DETAIL,
        R.id.albumListPageFragment to Kind.DETAIL,
        R.id.artistListPageFragment to Kind.DETAIL,
        R.id.playlistPageFragment to Kind.DETAIL,
        R.id.playlistEditorFragment to Kind.DETAIL,
        R.id.podcastChannelCatalogueFragment to Kind.DETAIL,
        R.id.podcastChannelPageFragment to Kind.DETAIL,
        R.id.directoryFragment to Kind.DETAIL,
        R.id.indexFragment to Kind.DETAIL,
        R.id.equalizerFragment to Kind.DETAIL,
        R.id.pendingChangesFragment to Kind.DETAIL,
        R.id.landingFragment to Kind.UNANIMATED,
        R.id.loginFragment to Kind.UNANIMATED,
    )

    /** The destinations the registry knows. */
    @JvmStatic
    fun classifiedDestinations(): Set<Int> = kinds.keys

    /** The kind of a navigation destination; null when it is not classified. */
    @JvmStatic
    fun kindOf(destinationId: Int): Kind? = kinds[destinationId]

    // ---- the transitions -------------------------------------------------------------------

    private val standardEasing = PathInterpolatorCompat.create(0.2f, 0f, 0f, 1f)

    private fun sharedAxis(forward: Boolean): Transition =
        MaterialSharedAxis(MaterialSharedAxis.X, forward).apply {
            duration = SHARED_AXIS_DURATION_MS
            interpolator = standardEasing
        }

    private fun fadeThrough(): Transition =
        MaterialFadeThrough().apply {
            duration = FADE_THROUGH_DURATION_MS
            interpolator = standardEasing
            (secondaryAnimatorProvider as ScaleProvider).incomingStartScale = FADE_THROUGH_START_SCALE
        }

    /**
     * What a screen of [kind] gets when it arrives in [mode]. Nothing at all when [animationsEnabled]
     * is false or the kind never moves.
     */
    @JvmStatic
    fun transitionsFor(kind: Kind, mode: Mode, animationsEnabled: Boolean): Transitions {
        if (!animationsEnabled || kind == Kind.UNANIMATED) return Transitions(null, null, null, null)
        return when (mode) {
            Mode.NORMAL -> Transitions(sharedAxis(true), sharedAxis(true), sharedAxis(false), sharedAxis(false))
            Mode.TAB_SWITCH -> Transitions(fadeThrough(), fadeThrough(), fadeThrough(), fadeThrough())
            // It stays still on the way in; leaving it later is as for any screen.
            Mode.CUT -> Transitions(null, sharedAxis(true), sharedAxis(false), sharedAxis(false))
        }
    }

    /** Same as above, reading the user's setting. */
    @JvmStatic
    fun transitionsFor(context: Context, kind: Kind, mode: Mode): Transitions =
        transitionsFor(kind, mode, MotionPreference.animationsEnabled(context))

    /**
     * What the screen being left needs for a [mode] other than the usual one: how it leaves and
     * how it is revealed again. The same transitions as the arriving screen get, so both sides of
     * the change move the same way.
     */
    private fun departingTransitions(mode: Mode, animationsEnabled: Boolean): Transitions =
        if (!animationsEnabled || mode == Mode.CUT) {
            Transitions(null, null, null, null)
        } else {
            Transitions(null, fadeThrough(), fadeThrough(), fadeThrough())
        }

    // ---- announcing a change that is not the usual forward or back ------------------------------

    private var pendingTarget = NO_TARGET
    private var pendingMode = Mode.NORMAL

    // Screens that were left with a different mode; they get their usual transitions back when shown.
    private val departed = WeakHashMap<Fragment, Boolean>()

    private const val NO_TARGET = 0

    /**
     * Call just before a bottom bar tab is opened: the screen showing and the tab fade through.
     * [departing] is the screen being left, if any.
     */
    @JvmStatic
    fun prepareTabSwitch(departing: Fragment?, targetDestinationId: Int) {
        if (kindOf(targetDestinationId) != Kind.TAB) return
        announce(departing, targetDestinationId, Mode.TAB_SWITCH)
    }

    /** Call just before a navigation that must not move: login to home, the first screen, a reset. */
    @JvmStatic
    fun prepareCut(departing: Fragment?, targetDestinationId: Int) {
        announce(departing, targetDestinationId, Mode.CUT)
    }

    /** Forget an announcement whose navigation did not happen. */
    @JvmStatic
    fun cancelPending() {
        pendingTarget = NO_TARGET
        pendingMode = Mode.NORMAL
    }

    private fun announce(departing: Fragment?, targetDestinationId: Int, mode: Mode) {
        pendingTarget = targetDestinationId
        pendingMode = mode
        val context = departing?.context ?: return
        departingTransitions(mode, MotionPreference.animationsEnabled(context)).let {
            departing.exitTransition = it.exit
            departing.reenterTransition = it.reenter
            departing.returnTransition = it.ret
        }
        departed[departing] = true
    }

    /** The mode announced for [destinationId], which is used up; the usual one when none is. */
    private fun consumeMode(destinationId: Int): Mode {
        val mode = if (pendingTarget == destinationId) pendingMode else Mode.NORMAL
        cancelPending()
        return mode
    }

    // ---- wiring ------------------------------------------------------------------------------

    /** Register on the activity's fragment manager, recursive, before its state is restored. */
    @JvmStatic
    fun callbacks(): FragmentManager.FragmentLifecycleCallbacks = Callbacks()

    private class Callbacks : FragmentManager.FragmentLifecycleCallbacks() {
        override fun onFragmentPreAttached(fm: FragmentManager, f: Fragment, context: Context) {
            if (f is DialogFragment) return
            val host = f.parentFragment as? NavHostFragment ?: return
            val destinationId = destinationOf(host, f) ?: return
            val kind = kindOf(destinationId) ?: return
            transitionsFor(context, kind, consumeMode(destinationId)).applyTo(f)
        }

        override fun onFragmentViewCreated(fm: FragmentManager, f: Fragment, v: View, savedInstanceState: android.os.Bundle?) {
            if (f is DialogFragment) return
            val parent = f.parentFragment
            if (parent is NavHostFragment) {
                val kind = destinationOf(parent, f)?.let { kindOf(it) } ?: return
                if (kind != Kind.UNANIMATED) prepareView(v)
            } else if (parent is ScreenTransitionHost) {
                prepareView(v)
            }
        }

        override fun onFragmentResumed(fm: FragmentManager, f: Fragment) {
            if (f is DialogFragment) return
            val host = f.parentFragment as? NavHostFragment ?: return
            val kind = destinationOf(host, f)?.let { kindOf(it) } ?: return
            if (kind == Kind.UNANIMATED) return
            val enabled = MotionPreference.animationsEnabled(f.requireContext())
            val usual = transitionsFor(kind, Mode.NORMAL, enabled)
            // What a tab switch or a cut changed for leaving this screen is over; it is shown again.
            f.exitTransition = usual.exit
            f.reenterTransition = usual.reenter
            if (departed.remove(f) != null) f.returnTransition = usual.ret
        }
    }

    /** The destination of a screen of the navigation host, by its class; null when it has none. */
    private fun destinationOf(host: NavHostFragment, fragment: Fragment): Int? =
        try {
            host.navController.graph
                .firstOrNull { it is FragmentNavigator.Destination && it.className == fragment.javaClass.name }
                ?.id
        } catch (e: IllegalStateException) {
            null
        }

    /**
     * Two screens overlap while one goes and the other comes: each has to be a solid whole that moves
     * as one piece, not a pile of views with the other screen showing through.
     */
    private fun prepareView(view: View) {
        if (view is ViewGroup) ViewGroupCompat.setTransitionGroup(view, true)
        if (view.background == null) {
            view.setBackgroundColor(MaterialColors.getColor(view, com.google.android.material.R.attr.colorSurface))
        }
    }

    // ---- pages inside a screen -----------------------------------------------------------------

    /** Where a page sits in a screen that holds its own pages, such as the settings. */
    enum class PageRole {
        /** The first page: it is there with the screen, so it does not come in by itself. */
        ROOT,

        /** A page opened from another page. */
        PAGE,
    }

    /** Gives a page of a [ScreenTransitionHost] its transitions. */
    @JvmStatic
    fun applyToPage(context: Context, page: Fragment, role: PageRole) {
        val usual = transitionsFor(context, Kind.DETAIL, if (role == PageRole.ROOT) Mode.CUT else Mode.NORMAL)
        Transitions(usual.enter, usual.exit, usual.reenter, if (role == PageRole.ROOT) null else usual.ret).applyTo(page)
    }
}

/** A screen that moves its own pages with [ScreenTransitions.applyToPage] and wants them solid. */
interface ScreenTransitionHost
