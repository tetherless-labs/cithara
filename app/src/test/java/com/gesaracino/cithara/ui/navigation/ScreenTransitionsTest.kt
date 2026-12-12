package com.gesaracino.cithara.ui.navigation

import android.animation.ValueAnimator
import android.content.Context
import android.os.Bundle
import android.os.Looper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.core.view.ViewGroupCompat
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentActivity
import androidx.fragment.app.FragmentContainerView
import androidx.navigation.createGraph
import androidx.navigation.fragment.NavHostFragment
import androidx.navigation.fragment.fragment
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.R
import com.google.android.material.transition.MaterialFadeThrough
import com.google.android.material.transition.MaterialSharedAxis
import com.google.android.material.transition.ScaleProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import java.io.File

/**
 * The motion between screens: what each kind of change gets, nothing at all with animations off,
 * that every screen of the navigation graph is covered, and that it really is applied to the
 * screens a navigation host creates.
 */
@RunWith(AndroidJUnit4::class)
class ScreenTransitionsTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    @After
    fun restore() {
        setAnimatorDurationScale(1f)
        ScreenTransitions.cancelPending()
    }

    /** ValueAnimator caches the scale for the process; the system updates it, the test does it. */
    private fun setAnimatorDurationScale(scale: Float) {
        ValueAnimator::class.java.getDeclaredMethod("setDurationScale", Float::class.javaPrimitiveType)
            .apply { isAccessible = true }
            .invoke(null, scale)
    }

    // A fragment's transitions are typed Any? by the framework.
    private fun assertSharedAxis(forward: Boolean, transition: Any?) {
        assertTrue("expected a shared axis but was $transition", transition is MaterialSharedAxis)
        transition as MaterialSharedAxis
        assertEquals(MaterialSharedAxis.X, transition.axis)
        assertEquals(forward, transition.isForward)
        assertEquals(250L, transition.duration)
        assertNotNull(transition.interpolator)
    }

    private fun assertFadeThrough(transition: Any?) {
        assertTrue("expected a fade through but was $transition", transition is MaterialFadeThrough)
        transition as MaterialFadeThrough
        assertEquals(200L, transition.duration)
        assertNotNull(transition.interpolator)
        assertEquals(0.92f, (transition.secondaryAnimatorProvider as ScaleProvider).incomingStartScale, 0f)
    }

    // ---- what each change gets ----------------------------------------------------------------

    @Test
    fun openingAScreenIsASharedAxisOnXAndBackIsItsReverse() {
        val t = ScreenTransitions.transitionsFor(ScreenTransitions.Kind.DETAIL, ScreenTransitions.Mode.NORMAL, true)
        assertSharedAxis(true, t.enter)
        assertSharedAxis(true, t.exit)
        assertSharedAxis(false, t.reenter)
        assertSharedAxis(false, t.ret)
    }

    @Test
    fun aTabSwitchFadesThroughWithNoSidewaysMotion() {
        val t = ScreenTransitions.transitionsFor(ScreenTransitions.Kind.TAB, ScreenTransitions.Mode.TAB_SWITCH, true)
        listOf(t.enter, t.exit, t.reenter, t.ret).forEach { assertFadeThrough(it) }
    }

    @Test
    fun aCutDoesNotMoveOnTheWayInButLeavesLikeAnyScreen() {
        val t = ScreenTransitions.transitionsFor(ScreenTransitions.Kind.TAB, ScreenTransitions.Mode.CUT, true)
        assertNull(t.enter)
        assertSharedAxis(true, t.exit)
        assertSharedAxis(false, t.reenter)
        assertSharedAxis(false, t.ret)
    }

    @Test
    fun withAnimationsOffNothingMoves() {
        for (kind in ScreenTransitions.Kind.values()) for (mode in ScreenTransitions.Mode.values()) {
            val t = ScreenTransitions.transitionsFor(kind, mode, false)
            assertNull("$kind $mode", t.enter)
            assertNull("$kind $mode", t.exit)
            assertNull("$kind $mode", t.reenter)
            assertNull("$kind $mode", t.ret)
        }
    }

    @Test
    fun theStartAndLoginScreensNeverMove() {
        for (mode in ScreenTransitions.Mode.values()) {
            val t = ScreenTransitions.transitionsFor(ScreenTransitions.Kind.UNANIMATED, mode, true)
            assertNull(t.enter)
            assertNull(t.exit)
            assertNull(t.reenter)
            assertNull(t.ret)
        }
    }

    @Test
    fun theUserSettingDecides() {
        assertSharedAxis(
            true,
            ScreenTransitions.transitionsFor(context, ScreenTransitions.Kind.DETAIL, ScreenTransitions.Mode.NORMAL).enter,
        )
        setAnimatorDurationScale(0f)
        assertNull(ScreenTransitions.transitionsFor(context, ScreenTransitions.Kind.DETAIL, ScreenTransitions.Mode.NORMAL).enter)
        assertNull(ScreenTransitions.transitionsFor(context, ScreenTransitions.Kind.TAB, ScreenTransitions.Mode.TAB_SWITCH).enter)
    }

    @Test
    fun theRootPageOfAScreenDoesNotComeInByItself() {
        val root = Fragment()
        ScreenTransitions.applyToPage(context, root, ScreenTransitions.PageRole.ROOT)
        assertNull(root.enterTransition)
        assertSharedAxis(true, root.exitTransition)
        assertSharedAxis(false, root.reenterTransition)

        val page = Fragment()
        ScreenTransitions.applyToPage(context, page, ScreenTransitions.PageRole.PAGE)
        assertSharedAxis(true, page.enterTransition)
        assertSharedAxis(false, page.returnTransition)

        setAnimatorDurationScale(0f)
        val still = Fragment()
        ScreenTransitions.applyToPage(context, still, ScreenTransitions.PageRole.PAGE)
        assertNull(still.enterTransition)
        assertNull(still.returnTransition)
    }

    // ---- the navigation graph is covered -------------------------------------------------------

    private val resDir: File = listOf("src/main/res", "app/src/main/res").map { File(it) }.first { it.isDirectory }
    private val navGraph: String = File(resDir, "navigation/nav_graph.xml").readText()

    private fun ids(tag: String): List<String> =
        Regex("<$tag\\b[^>]*?android:id=\"@\\+id/(\\w+)\"", RegexOption.DOT_MATCHES_ALL)
            .findAll(navGraph).map { it.groupValues[1] }.toList()

    private fun idOf(name: String): Int = R.id::class.java.getField(name).getInt(null)

    @Test
    fun everyFragmentDestinationOfTheGraphIsClassified() {
        val fragments = ids("fragment")
        assertTrue("no fragment destinations found", fragments.size > 20)
        val missing = fragments.filter { ScreenTransitions.kindOf(idOf(it)) == null }
        assertTrue("destinations the transitions do not know: $missing", missing.isEmpty())
    }

    @Test
    fun theRegistryHoldsNothingButDestinationsOfTheGraph() {
        val inGraph = ids("fragment").map { idOf(it) }.toSet()
        val extra = ScreenTransitions.classifiedDestinations() - inGraph
        assertTrue("classified but not in nav_graph.xml: $extra", extra.isEmpty())
    }

    @Test
    fun dialogsAndSheetsAreNotClassified() {
        val dialogs = ids("dialog")
        assertTrue(dialogs.isNotEmpty())
        for (dialog in dialogs) assertNull(dialog, ScreenTransitions.kindOf(idOf(dialog)))
    }

    @Test
    fun theBottomBarTabsAreTheTabs() {
        val menu = File(resDir, "menu/bottom_nav_menu.xml").readText()
        val tabs = Regex("android:id=\"@\\+id/(\\w+)\"").findAll(menu).map { idOf(it.groupValues[1]) }.toSet()
        val kindsOfTabs = ScreenTransitions.classifiedDestinations()
            .filter { ScreenTransitions.kindOf(it) == ScreenTransitions.Kind.TAB }.toSet()
        assertEquals(tabs, kindsOfTabs)
    }

    @Test
    fun theStartAndLoginScreensAreTheOnesThatDoNotMove() {
        assertEquals(ScreenTransitions.Kind.UNANIMATED, ScreenTransitions.kindOf(R.id.landingFragment))
        assertEquals(ScreenTransitions.Kind.UNANIMATED, ScreenTransitions.kindOf(R.id.loginFragment))
        assertEquals(ScreenTransitions.Kind.DETAIL, ScreenTransitions.kindOf(R.id.albumPageFragment))
        assertEquals(ScreenTransitions.Kind.DETAIL, ScreenTransitions.kindOf(R.id.settingsFragment))
    }

    // ---- nothing sets a transition behind the helper's back -------------------------------------

    private val mainSources: File = listOf("src/main/java", "app/src/main/java").map { File(it) }.first { it.isDirectory }

    @Test
    fun theGraphHasNoAnimationsOfItsOwn() {
        assertFalse(Regex("(enterAnim|exitAnim|popEnterAnim|popExitAnim)=").containsMatchIn(navGraph))
    }

    @Test
    fun onlyTheHelperSetsTransitions() {
        val pattern = Regex(
            """\b(setEnterTransition|setExitTransition|setReenterTransition|setReturnTransition|""" +
                """setSharedElement\w*Transition|setCustomAnimations|setEnterAnim|setExitAnim|""" +
                """setPopEnterAnim|setPopExitAnim)\b|\b(enterTransition|exitTransition|reenterTransition|""" +
                """returnTransition)\s*=""",
        )
        val offenders = mainSources.walkTopDown()
            .filter { it.isFile && (it.extension == "java" || it.extension == "kt") }
            .filter { it.name != "ScreenTransitions.kt" }
            .filter { pattern.containsMatchIn(it.readText()) }
            .map { it.name }.toList()
        assertTrue("these set a transition themselves instead of ScreenTransitions: $offenders", offenders.isEmpty())
    }

    @Test
    fun theActivityRegistersTheHelperBeforeItsFragmentsAreRestored() {
        val source = File(mainSources, "com/gesaracino/cithara/ui/activity/MainActivity.java").readText()
        val register = source.indexOf("ScreenTransitions.callbacks()")
        val superCreate = source.indexOf("super.onCreate(savedInstanceState)")
        assertTrue(register > 0)
        assertTrue(register < superCreate)
    }

    @Test
    fun theBottomBarAnnouncesATabSwitch() {
        val source = File(mainSources, "com/gesaracino/cithara/navigation/NavigationHelper.java").readText()
        assertTrue(source.contains("ScreenTransitions.prepareTabSwitch("))
    }

    // ---- applied to the screens a navigation host creates --------------------------------------

    abstract class BlankScreen : Fragment() {
        override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View =
            FrameLayout(inflater.context)
    }

    class Home : BlankScreen()

    class Library : BlankScreen()

    class Album : BlankScreen()

    class Login : BlankScreen()

    class Host : FragmentActivity() {
        override fun onCreate(savedInstanceState: Bundle?) {
            setTheme(R.style.AppTheme)
            supportFragmentManager.registerFragmentLifecycleCallbacks(ScreenTransitions.callbacks(), true)
            super.onCreate(savedInstanceState)
            setContentView(FragmentContainerView(this).apply { id = R.id.nav_host_fragment })
        }
    }

    private class Rig(start: Int) {
        val activity: Host = Robolectric.buildActivity(Host::class.java).setup().get()
        val host = NavHostFragment()

        init {
            activity.supportFragmentManager.beginTransaction()
                .replace(R.id.nav_host_fragment, host).setPrimaryNavigationFragment(host).commitNow()
            host.navController.graph = host.navController.createGraph(startDestination = start) {
                fragment<Home>(R.id.homeFragment)
                fragment<Library>(R.id.libraryFragment)
                fragment<Album>(R.id.albumPageFragment)
                fragment<Login>(R.id.loginFragment)
            }
            idle()
        }

        fun idle() = shadowOf(Looper.getMainLooper()).idle()

        fun visible(): Fragment = host.childFragmentManager.primaryNavigationFragment!!

        fun navigate(id: Int) {
            host.navController.navigate(id)
            idle()
        }
    }

    @Test
    fun aScreenOpenedFromAnotherSlidesInAndTheOldOneSlidesOut() {
        val rig = Rig(R.id.homeFragment)
        val home = rig.visible()
        assertSharedAxis(true, home.exitTransition)
        assertSharedAxis(false, home.reenterTransition)

        rig.navigate(R.id.albumPageFragment)
        val album = rig.visible()
        assertTrue(album is Album)
        assertSharedAxis(true, album.enterTransition)
        assertSharedAxis(true, album.exitTransition)
        assertSharedAxis(false, album.reenterTransition)
        assertSharedAxis(false, album.returnTransition)
        // The screen is solid and moves as one piece.
        assertTrue(ViewGroupCompat.isTransitionGroup(album.requireView() as ViewGroup))
        assertNotNull(album.requireView().background)
    }

    @Test
    fun withAnimationsOffTheHostGivesNoTransitions() {
        setAnimatorDurationScale(0f)
        val rig = Rig(R.id.homeFragment)
        rig.navigate(R.id.albumPageFragment)
        val album = rig.visible()
        assertNull(album.enterTransition)
        assertNull(album.exitTransition)
        assertNull(album.reenterTransition)
        assertNull(album.returnTransition)
    }

    @Test
    fun switchingTabsFadesThroughAndTheOldScreenAsWell() {
        val rig = Rig(R.id.homeFragment)
        val home = rig.visible()
        ScreenTransitions.prepareTabSwitch(home, R.id.libraryFragment)
        assertFadeThrough(home.exitTransition)
        assertFadeThrough(home.reenterTransition)

        rig.navigate(R.id.libraryFragment)
        val library = rig.visible()
        assertTrue(library is Library)
        assertFadeThrough(library.enterTransition)
        assertFadeThrough(library.returnTransition)
        // Once it is showing, leaving it for a detail screen is the usual slide again.
        assertSharedAxis(true, library.exitTransition)
        assertSharedAxis(false, library.reenterTransition)
    }

    @Test
    fun aTabSwitchIsAnnouncedOnlyForTheTabs() {
        val rig = Rig(R.id.homeFragment)
        val home = rig.visible()
        ScreenTransitions.prepareTabSwitch(home, R.id.albumPageFragment)
        assertSharedAxis(true, home.exitTransition)
        rig.navigate(R.id.albumPageFragment)
        assertSharedAxis(true, rig.visible().enterTransition)
    }

    @Test
    fun anAnnouncementIsUsedOnce() {
        val rig = Rig(R.id.homeFragment)
        ScreenTransitions.prepareTabSwitch(rig.visible(), R.id.libraryFragment)
        rig.navigate(R.id.libraryFragment)
        rig.navigate(R.id.albumPageFragment)
        assertSharedAxis(true, rig.visible().enterTransition)
    }

    @Test
    fun theScreenAfterTheLoginAppearsAtOnce() {
        val rig = Rig(R.id.loginFragment)
        val login = rig.visible()
        assertNull(login.enterTransition)
        assertNull(login.exitTransition)

        ScreenTransitions.prepareCut(login, R.id.homeFragment)
        rig.navigate(R.id.homeFragment)
        val home = rig.visible()
        assertTrue(home is Home)
        assertNull(home.enterTransition)
        // From there on it behaves as any screen.
        assertSharedAxis(true, home.exitTransition)
        assertSharedAxis(false, home.reenterTransition)
    }

    @Test
    fun theLoginScreenItselfNeverMoves() {
        val rig = Rig(R.id.homeFragment)
        rig.navigate(R.id.loginFragment)
        val login = rig.visible()
        assertNull(login.enterTransition)
        assertNull(login.exitTransition)
        assertNull(login.reenterTransition)
        assertNull(login.returnTransition)
    }
}
