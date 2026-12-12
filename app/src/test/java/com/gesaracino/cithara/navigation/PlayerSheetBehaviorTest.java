package com.gesaracino.cithara.navigation;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.os.Parcelable;
import android.view.View;
import android.widget.FrameLayout;

import androidx.coordinatorlayout.widget.CoordinatorLayout;
import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;

import com.google.android.material.bottomsheet.BottomSheetBehavior;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.shadows.ShadowLooper;

/**
 * The player sheet must not be hideable by the user (swipe down used to clear the queue), but the
 * app has to be able to hide it in code. It is non-hideable (blocking drag, fling and the
 * accessibility dismiss action) and is hideable only while hidden.
 * <p>
 * The sheet is not laid out in most tests, so state changes are applied synchronously. The laid-out
 * test only checks what does not depend on the settle animation.
 */
@RunWith(AndroidJUnit4.class)
public class PlayerSheetBehaviorTest {

    private static class Fixture {
        final CoordinatorLayout parent;
        final FrameLayout sheet;
        final PlayerSheetBehavior<FrameLayout> behavior;

        Fixture(Context context) {
            parent = new CoordinatorLayout(context);
            sheet = new FrameLayout(context);
            behavior = new PlayerSheetBehavior<>();
            behavior.setHideable(false); // like behavior_hideable="false" in activity_main.xml
            behavior.setPeekHeight(100);
            CoordinatorLayout.LayoutParams params = new CoordinatorLayout.LayoutParams(
                    CoordinatorLayout.LayoutParams.MATCH_PARENT, 1000);
            params.setBehavior(behavior);
            parent.addView(sheet, params);
        }
    }

    private static Fixture fixture() {
        return new Fixture(ApplicationProvider.getApplicationContext());
    }

    @Test
    public void behaviorIsAttachedToTheSheet() {
        Fixture f = fixture();
        assertTrue(BottomSheetBehavior.from(f.sheet) instanceof PlayerSheetBehavior);
    }

    @Test
    public void startsNotHideable() {
        assertFalse(fixture().behavior.isHideable());
    }

    @Test
    public void hidingFromCodeReachesHiddenAndKeepsTheSheetHideable() {
        Fixture f = fixture();

        f.behavior.setState(BottomSheetBehavior.STATE_HIDDEN);

        assertEquals(BottomSheetBehavior.STATE_HIDDEN, f.behavior.getState());
        assertTrue(f.behavior.isHideable());
    }

    @Test
    public void collapsingAndExpandingLeaveTheSheetNotHideable() {
        Fixture f = fixture();

        f.behavior.setState(BottomSheetBehavior.STATE_COLLAPSED);
        assertEquals(BottomSheetBehavior.STATE_COLLAPSED, f.behavior.getState());
        assertFalse(f.behavior.isHideable());

        f.behavior.setState(BottomSheetBehavior.STATE_EXPANDED);
        assertEquals(BottomSheetBehavior.STATE_EXPANDED, f.behavior.getState());
        assertFalse(f.behavior.isHideable());
    }

    @Test
    public void showingAHiddenSheetMakesItNotHideableAgain() {
        Fixture f = fixture();
        f.behavior.setState(BottomSheetBehavior.STATE_HIDDEN);

        f.behavior.setState(BottomSheetBehavior.STATE_COLLAPSED);

        assertEquals(BottomSheetBehavior.STATE_COLLAPSED, f.behavior.getState());
        assertFalse(f.behavior.isHideable());
    }

    @Test
    public void restoredHiddenStateIsHideableSoItIsLaidOutBelowTheScreen() {
        Context context = ApplicationProvider.getApplicationContext();
        Fixture before = new Fixture(context);
        before.behavior.setState(BottomSheetBehavior.STATE_HIDDEN);
        Parcelable saved = before.behavior.onSaveInstanceState(before.parent, before.sheet);

        Fixture after = new Fixture(context); // a fresh, non-hideable behavior, as after a rotation
        assertFalse(after.behavior.isHideable());
        after.behavior.onRestoreInstanceState(after.parent, after.sheet, saved);

        assertEquals(BottomSheetBehavior.STATE_HIDDEN, after.behavior.getState());
        assertTrue(after.behavior.isHideable());
    }

    @Test
    public void restoredCollapsedStateStaysNotHideable() {
        Context context = ApplicationProvider.getApplicationContext();
        Fixture before = new Fixture(context);
        before.behavior.setState(BottomSheetBehavior.STATE_COLLAPSED);
        Parcelable saved = before.behavior.onSaveInstanceState(before.parent, before.sheet);

        Fixture after = new Fixture(context);
        after.behavior.onRestoreInstanceState(after.parent, after.sheet, saved);

        assertEquals(BottomSheetBehavior.STATE_COLLAPSED, after.behavior.getState());
        assertFalse(after.behavior.isHideable());
    }

    @Test
    public void laidOutSheetIsHideableAsSoonAsAHideIsRequested() {
        Fixture f = fixture();
        f.parent.measure(
                View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(1920, View.MeasureSpec.EXACTLY));
        f.parent.layout(0, 0, 1080, 1920);
        ShadowLooper.idleMainLooper();
        assertFalse(f.behavior.isHideable());

        f.behavior.setState(BottomSheetBehavior.STATE_HIDDEN);

        // The slide down is animated, so the state may still be settling; the flag must already allow it
        assertTrue(f.behavior.isHideable());
    }
}
