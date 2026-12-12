package com.gesaracino.cithara.navigation;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.os.Bundle;
import android.view.View;
import android.widget.FrameLayout;

import androidx.coordinatorlayout.widget.CoordinatorLayout;
import androidx.fragment.app.FragmentActivity;

import com.google.android.material.bottomsheet.BottomSheetBehavior;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.shadows.ShadowLooper;

import java.util.concurrent.TimeUnit;

/**
 * Rotating the phone, switching dark mode or changing the font size recreates the activity, and the
 * full player used to come back as the mini player. The helper saves whether the player was open
 * and opens it again in the new sheet, before its first layout, so that nothing collapses it on the way.
 */
@RunWith(RobolectricTestRunner.class)
public class PlayerSheetRestoreTest {

    /** One activity's sheet, like the one in activity_main.xml: not hideable, peeking. */
    private static class Screen {
        final PlayerSheetBehavior<View> behavior = new PlayerSheetBehavior<>();
        final CoordinatorLayout parent;
        final FrameLayout sheet;
        final BottomSheetHelper helper;

        Screen() {
            FragmentActivity activity = Robolectric.buildActivity(FragmentActivity.class).setup().get();
            parent = new CoordinatorLayout(activity);
            sheet = new FrameLayout(activity);
            behavior.setHideable(false);
            behavior.setPeekHeight(100);
            CoordinatorLayout.LayoutParams params = new CoordinatorLayout.LayoutParams(
                    CoordinatorLayout.LayoutParams.MATCH_PARENT, 1000);
            params.setBehavior(behavior);
            parent.addView(sheet, params);
            helper = new BottomSheetHelper(behavior, sheet, activity.getSupportFragmentManager());
        }

        void layOut() {
            parent.measure(
                    View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(1920, View.MeasureSpec.EXACTLY));
            parent.layout(0, 0, 1080, 1920);
        }
    }

    private static void settle() {
        ShadowLooper.idleMainLooper(1, TimeUnit.SECONDS);
    }

    @Test
    public void anOpenPlayerIsSavedAsExpanded() {
        Screen screen = new Screen();
        screen.layOut();
        screen.helper.expand();
        settle();

        Bundle saved = new Bundle();
        screen.helper.saveState(saved);

        assertTrue(BottomSheetHelper.wasExpanded(saved));
    }

    @Test
    public void aCollapsedPlayerIsSavedAsNotExpanded() {
        Screen screen = new Screen();
        screen.layOut();
        screen.behavior.setState(BottomSheetBehavior.STATE_COLLAPSED);
        settle();

        Bundle saved = new Bundle();
        screen.helper.saveState(saved);

        assertFalse(BottomSheetHelper.wasExpanded(saved));
    }

    @Test
    public void aPlayerThatIsClosingIsNotKept() {
        Screen screen = new Screen();
        screen.layOut();
        screen.helper.expand();
        settle();
        screen.helper.setState(BottomSheetBehavior.STATE_COLLAPSED);
        // still settling down, but no longer heading for expanded

        Bundle saved = new Bundle();
        screen.helper.saveState(saved);

        assertFalse(BottomSheetHelper.wasExpanded(saved));
    }

    @Test
    public void noSavedStateAndAnEmptyOneAreNotExpanded() {
        assertFalse(BottomSheetHelper.wasExpanded(null));
        assertFalse(BottomSheetHelper.wasExpanded(new Bundle()));
    }

    @Test
    public void theNewSheetOpensExpandedOnItsFirstLayoutAndStaysSo() {
        Screen before = new Screen();
        before.layOut();
        before.helper.expand();
        settle();
        Bundle saved = new Bundle();
        before.helper.saveState(saved);

        // The recreated activity: a new sheet, collapsed by default, and the player asked to reopen.
        Screen after = new Screen();
        assertTrue(BottomSheetHelper.wasExpanded(saved));
        after.helper.restoreExpanded();
        after.layOut();

        // Expanded at once: the first layout puts it there, no animation under way.
        assertEquals(BottomSheetBehavior.STATE_EXPANDED, after.behavior.getState());
        assertTrue(after.helper.isExpanded());

        // The start-up check (which would show the mini player after 100 ms) leaves it alone: with a
        // null view model it would crash if it ran its delayed step.
        after.helper.checkAfterStateChanged(null);
        settle();
        assertEquals(BottomSheetBehavior.STATE_EXPANDED, after.behavior.getState());
    }

    @Test
    public void aPlayerThatWasNotOpenIsNotRestoredOpen() {
        Screen before = new Screen();
        before.layOut();
        Bundle saved = new Bundle();
        before.helper.saveState(saved);

        Screen after = new Screen();
        if (BottomSheetHelper.wasExpanded(saved)) after.helper.restoreExpanded();
        after.layOut();

        assertEquals(BottomSheetBehavior.STATE_COLLAPSED, after.behavior.getState());
        assertFalse(after.helper.isExpanded());
    }
}
