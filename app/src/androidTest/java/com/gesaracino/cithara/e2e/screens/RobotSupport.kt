package com.gesaracino.cithara.e2e.screens

import android.os.SystemClock
import androidx.annotation.StringRes
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.Condition
import androidx.test.uiautomator.Direction
import androidx.test.uiautomator.StaleObjectException
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import com.gesaracino.cithara.e2e.support.E2eSecrets
import java.util.regex.Pattern

/*
 * Screen robots of the end-to-end tests (E2E-004). One robot per screen drives the real app through
 * UI Automator: it is the only place that knows resource ids, so a layout change breaks one file.
 *
 * Rules every robot follows:
 * - **Handles.** A resource id of the app (`Ui.id`, the package of the running app, so a debug build,
 *   a libre build and a release build all work), or a text that the app shows. Texts come from
 *   the app's own string resources (`Ui.string(R.string...)`), never typed in, so the tests follow
 *   the device language and a renamed string breaks the build, not a run. The only literal texts are
 *   the ones of the dataset (`tools/api-compat/dataset`), which a test passes in.
 * - **Rows have no id.** A list row is found by its text, each time: the Library tab's rows come in
 *   random order, and Home's Discovery carousel moves (a robot never taps a card of it by position).
 * - **Waits.** Always by condition, with a timeout (`Ui.await`, `Ui.until`): UI Automator polls the
 *   screen, nothing here sleeps for a fixed time. A timeout fails with what was waited for.
 * - **Messages.** A failure names screens, ids and numbers. It never carries a credential, an
 *   address or a typed value: texts go through `Ui.safe`, which removes the run's user name and
 *   secret (`E2eSecrets`) and anything that looks like an address.
 * - **No UI dump.** Dumps (`uiautomator dump`, `dumpWindowHierarchy`) can fail once a media session
 *   exists ("could not get idle state"), so nothing here uses them.
 *
 * A robot never starts the app, signs in or resets state: the test does that with the support of
 * `e2e/support` (E2eRule, Provisioner, StateReset), then hands the screen over to a robot.
 */

/**
 * The line to give `UiAutomation.executeShellCommand` / `UiDevice.executeShellCommand` for a command that starts with
 * `su` (API 24 and the other versions before Android 11).
 *
 * Those versions run the line with `Runtime.exec` inside the process that serves UI Automator, and when that process
 * is the `shell` domain the SELinux transition shell -> su is refused (`security_bounded_transition` denied, "Cannot
 * run program su: error=13"; `adb shell su` works, the instrumentation's shell does not). Worse, the exception is
 * uncaught there: it kills the process that serves UI Automator and with it the whole instrumentation (status 137, the
 * rest of the class is lost). Run through `sh -c`, the refusal is only an empty answer, which the callers already treat
 * as "no root" (`DeviceRoot.canChangeTheFirewall`, `Shell.hasRoot`) and skip with a reason. With `adb root` done before
 * the run (adbd and so the instrumentation run as root, no transition is needed) `su` works.
 *
 * The line becomes `sh -c su${IFS}0${IFS}...`: the platform splits a line at spaces and does not honour quotes, so the
 * spaces of the inner command are written as `${IFS}`, which the shell expands and splits again. The inner command has
 * no quote, pipe, redirection or `$`. Android 11 and later take the line as it is.
 */
internal fun rootShellLine(command: String): String {
    require(command.none { it in "'\"|&;<>$`\\()*?" }) { "a command that goes through su must not hold a shell metacharacter" }
    if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) return command
    return "sh -c " + command.trim().split(Regex("\\s+")).joinToString("\${IFS}")
}

/** The four tabs of the bottom bar (`R/menu/bottom_nav_menu.xml`), each with the id of its item. */
internal enum class Tab(val itemId: String) {
    HOME("homeFragment"),
    SEARCH("searchFragment"),
    LIBRARY("libraryFragment"),
    DOWNLOADS("downloadFragment"),
}

/** UI Automator helpers shared by the robots. */
internal object Ui {
    /** A whole screen appearing: a tab, a page that loads from the server. */
    const val SCREEN_TIMEOUT_MS = 20_000L

    /** One control reacting to a tap. */
    const val ACTION_TIMEOUT_MS = 10_000L

    /** A control that may or may not be there: how long to look before saying it is not. */
    const val GLANCE_TIMEOUT_MS = 2_000L

    private const val ATTEMPTS = 3
    private const val MAX_SCROLL_STEPS = 40
    private const val SWIPE_STEPS = 30
    private const val SWIPE_SETTLE_MS = 500L
    private val ADDRESS = Regex("(?i)\\b[a-z][a-z0-9+.-]*://\\S+")

    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()

    val device: UiDevice get() = UiDevice.getInstance(instrumentation)

    /** The package of the running app: `...cithara.debug` for a debug build. */
    val packageName: String get() = instrumentation.targetContext.packageName

    /** The view with this resource id (a name such as `album_page_play_button`) in the app. */
    fun id(name: String): BySelector = By.res(packageName, name)

    /** The view with this resource id and exactly this text. */
    fun id(name: String, text: String): BySelector = By.res(packageName, name).text(text)

    /** A text of the app's own resources, in the language the app shows. */
    fun string(@StringRes resId: Int, vararg args: Any): String = instrumentation.targetContext.getString(resId, *args)

    /**
     * What the user typed in a field, from the accessibility [text] of its edit text. Before Android 8 the text of a field
     * inside a TextInputLayout is the value followed by ", " and the layout's hint ("name, Radio Name"); the hint
     * ([hint], a string resource of the app) is taken off the end. Where the text is the value alone it is returned as it is.
     */
    fun withoutHint(text: String, @StringRes hint: Int): String {
        val suffix = ", " + string(hint)
        return if (text.endsWith(suffix)) text.removeSuffix(suffix) else text
    }

    /** [text] with the run's user and secret and anything that looks like an address removed. */
    fun safe(text: String): String = E2eSecrets.scrub(text).replace(ADDRESS, "<address>")

    /** Fails the case. The message passes [safe] and says whether the app is in front. */
    fun fail(message: String): Nothing {
        val inFront = runCatching { device.currentPackageName == packageName }.getOrDefault(false)
        throw AssertionError(safe("$message (app in front: $inFront)"))
    }

    fun back() {
        device.pressBack()
    }

    fun isShown(selector: BySelector): Boolean = device.hasObject(selector)

    /** True when [selector] shows up within [timeoutMs]. */
    fun appears(selector: BySelector, timeoutMs: Long = GLANCE_TIMEOUT_MS): Boolean =
        device.wait(Until.hasObject(selector), timeoutMs) == true

    /** The view for [selector], waiting up to [timeoutMs]; fails with [what]. */
    fun await(what: String, selector: BySelector, timeoutMs: Long = SCREEN_TIMEOUT_MS): UiObject2 =
        device.wait(Until.findObject(selector), timeoutMs) ?: fail("timed out after $timeoutMs ms waiting for $what")

    /** Waits until [selector] is gone from the screen; fails with [what]. */
    fun awaitGone(what: String, selector: BySelector, timeoutMs: Long = SCREEN_TIMEOUT_MS) {
        if (device.wait(Until.gone(selector), timeoutMs) != true) fail("timed out after $timeoutMs ms waiting for $what to go")
    }

    /**
     * Waits until one of [selectors] is on screen and returns the index of the first that is; fails
     * with [what]. For a screen that ends in one of several states (a list, or its empty message).
     */
    fun awaitAny(what: String, vararg selectors: BySelector, timeoutMs: Long = SCREEN_TIMEOUT_MS): Int {
        val found = device.wait(
            object : Condition<UiDevice, Int?> {
                override fun apply(device: UiDevice): Int? =
                    selectors.indexOfFirst { runCatching { device.hasObject(it) }.getOrDefault(false) }.takeIf { it >= 0 }
            },
            timeoutMs,
        )
        return found ?: fail("timed out after $timeoutMs ms waiting for $what")
    }

    /**
     * Waits until [check] holds, evaluated again on every poll of UI Automator, for a condition that
     * is not "this view is there" (a text that reaches a value). A [check] that throws counts as not
     * holding yet (the screen moved under it); fails with [what].
     */
    fun until(what: String, timeoutMs: Long = SCREEN_TIMEOUT_MS, check: () -> Boolean) {
        val held = device.wait(
            object : Condition<UiDevice, Boolean?> {
                override fun apply(device: UiDevice): Boolean? = runCatching(check).getOrDefault(false).takeIf { it }
            },
            timeoutMs,
        )
        if (held != true) fail("timed out after $timeoutMs ms waiting for $what")
    }

    /** Taps the view for [selector] once it is there. A view that changed under the tap is looked up and tapped again. */
    fun tap(what: String, selector: BySelector, timeoutMs: Long = ACTION_TIMEOUT_MS) {
        retrying(what) { await(what, selector, timeoutMs).click() }
    }

    /** Taps the view for [selector] that is inside the view for [container] (the same selector can match views elsewhere). */
    fun tap(what: String, container: BySelector, selector: BySelector, timeoutMs: Long = ACTION_TIMEOUT_MS) {
        retrying(what) {
            val inside = await("the list that holds $what", container, timeoutMs).findObject(selector)
                ?: fail("timed out waiting for $what in its list")
            inside.click()
        }
    }

    /** The text of the view for [selector]; empty when it has none. */
    fun textOf(what: String, selector: BySelector, timeoutMs: Long = ACTION_TIMEOUT_MS): String =
        retrying(what) { await(what, selector, timeoutMs).text.orEmpty() }

    /** The texts of every view on screen that matches [selector], in screen order. */
    fun textsOf(selector: BySelector): List<String> =
        device.findObjects(selector).mapNotNull { runCatching { it.text }.getOrNull() }.filter { it.isNotEmpty() }

    /** True when the checkable view for [selector] is checked. */
    fun isChecked(what: String, selector: BySelector, timeoutMs: Long = ACTION_TIMEOUT_MS): Boolean =
        retrying(what) { await(what, selector, timeoutMs).isChecked }

    /** Puts [value] in the field for [selector]. The value is never put in a message. */
    fun type(what: String, selector: BySelector, value: String, timeoutMs: Long = ACTION_TIMEOUT_MS) {
        retrying(what) { await(what, selector, timeoutMs).text = value }
    }

    /**
     * Scrolls the list of [container] (or its first scrollable child) until [target] is on screen
     * and returns it; looks down first, then up. Fails with [what] when the list ends without it.
     * A target already on screen is returned without scrolling.
     */
    fun scrollTo(what: String, container: BySelector, target: BySelector, timeoutMs: Long = SCREEN_TIMEOUT_MS): UiObject2 {
        device.findObject(target)?.let { return it }
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        val list = scrollable(await("the list that holds $what", container, timeoutMs))
        for (direction in listOf(Direction.DOWN, Direction.UP)) {
            var steps = 0
            var before = onScreen()
            while (steps++ < MAX_SCROLL_STEPS && SystemClock.elapsedRealtime() < deadline) {
                swipe(list, direction)
                device.findObject(target)?.let { return it }
                // The list is at its end when a swipe changes nothing that shows.
                val after = onScreen()
                if (after == before) break
                before = after
            }
        }
        fail("$what is not in the list (scrolled to both ends)")
    }

    /** One swipe inside [list] (a drag in its middle, away from the edges where the system gestures are), slow enough not to fling. */
    private fun swipe(list: UiObject2, direction: Direction) {
        val bounds = list.visibleBounds
        val x = bounds.centerX()
        val low = bounds.top + (bounds.height() * 0.75f).toInt()
        val high = bounds.top + (bounds.height() * 0.30f).toInt()
        // DOWN: the content moves up under the finger, so the finger goes from low to high.
        if (direction == Direction.DOWN) device.swipe(x, low, x, high, SWIPE_STEPS) else device.swipe(x, high, x, low, SWIPE_STEPS)
        device.waitForIdle(SWIPE_SETTLE_MS)
    }

    /** What the app shows as text now, to tell whether a swipe moved anything. */
    private fun onScreen(): List<String> = textsOf(By.pkg(packageName).text(Pattern.compile(".+")))

    private fun scrollable(view: UiObject2): UiObject2 =
        if (view.isScrollable) view else view.findObject(By.scrollable(true)) ?: view

    /** Runs [block], again when the view it uses went stale; fails with [what] after [ATTEMPTS] tries. */
    private fun <T> retrying(what: String, block: () -> T): T {
        repeat(ATTEMPTS) {
            try {
                return block()
            } catch (_: StaleObjectException) {
                // The screen redrew between the lookup and the use: look up again.
            }
        }
        fail("$what kept changing under the robot ($ATTEMPTS tries)")
    }
}

/** The bottom bar of the main screen. */
internal object BottomBar {
    private val bar get() = Ui.id("bottom_navigation")

    /** Waits for the main screen to show its bottom bar. */
    fun waitForShown() {
        Ui.await("the bottom bar of the main screen", bar)
    }

    fun isShown(): Boolean = Ui.isShown(bar)

    /** Taps the tab's icon. */
    fun select(tab: Tab) {
        val item = Ui.await("the bottom bar", bar).findObject(Ui.id(tab.itemId))
            ?: Ui.fail("the bottom bar has no ${tab.name} tab on screen")
        item.click()
    }

    /** True when the tab's icon is shown as the selected one. */
    fun isSelected(tab: Tab): Boolean =
        Ui.isShown(bar) && Ui.device.findObject(bar)?.findObject(Ui.id(tab.itemId))?.isSelected == true
}
