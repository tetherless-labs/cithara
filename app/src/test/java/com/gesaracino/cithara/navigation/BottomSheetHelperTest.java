package com.gesaracino.cithara.navigation;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.view.View;
import android.widget.FrameLayout;

import androidx.coordinatorlayout.widget.CoordinatorLayout;
import androidx.fragment.app.FragmentActivity;

import com.google.android.material.bottomsheet.BottomSheetBehavior;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;

/**
 * The player sheet's behavior can still be settling when the activity is destroyed (Back started
 * the collapse, then a locale change recreated the activity). Its last state change then reached
 * the destroyed activity and crashed it. The helper must be able to detach every callback it holds.
 */
@RunWith(RobolectricTestRunner.class)
public class BottomSheetHelperTest {

    private static class Recorder extends BottomSheetBehavior.BottomSheetCallback {
        int states;
        int slides;

        @Override
        public void onStateChanged(View bottomSheet, int newState) {
            states++;
        }

        @Override
        public void onSlide(View bottomSheet, float slideOffset) {
            slides++;
        }
    }

    private static class Fixture {
        final PlayerSheetBehavior<View> behavior = new PlayerSheetBehavior<>();
        final BottomSheetHelper helper;

        Fixture() {
            FragmentActivity activity = Robolectric.buildActivity(FragmentActivity.class).setup().get();
            CoordinatorLayout parent = new CoordinatorLayout(activity);
            FrameLayout sheet = new FrameLayout(activity);
            behavior.setHideable(false);
            behavior.setPeekHeight(100);
            CoordinatorLayout.LayoutParams params = new CoordinatorLayout.LayoutParams(
                    CoordinatorLayout.LayoutParams.MATCH_PARENT, 1000);
            params.setBehavior(behavior);
            parent.addView(sheet, params);
            // The behavior reports state changes only once its sheet is laid out
            parent.measure(
                    View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(1920, View.MeasureSpec.EXACTLY));
            parent.layout(0, 0, 1080, 1920);
            helper = new BottomSheetHelper(behavior, sheet, activity.getSupportFragmentManager());
        }
    }

    @Test
    public void aCallbackAddedThroughTheHelperIsCalledOnStateChanges() {
        Fixture f = new Fixture();
        Recorder recorder = new Recorder();
        f.helper.addCallback(recorder);

        f.behavior.setState(BottomSheetBehavior.STATE_EXPANDED);

        assertTrue(recorder.states > 0);
    }

    @Test
    public void afterReleaseNoCallbackIsCalledAnymore() {
        Fixture f = new Fixture();
        Recorder first = new Recorder();
        Recorder second = new Recorder();
        f.helper.addCallback(first);
        f.helper.addCallback(second);

        f.helper.release();
        f.behavior.setState(BottomSheetBehavior.STATE_EXPANDED);
        f.behavior.setState(BottomSheetBehavior.STATE_COLLAPSED);

        assertEquals(0, first.states);
        assertEquals(0, second.states);
        assertEquals(0, first.slides);
    }

    @Test
    public void afterReleaseTheExpandedFlagIsNoLongerReset() {
        Fixture f = new Fixture();
        f.helper.expand();
        assertTrue(f.helper.isExpanded());

        f.helper.release();
        f.behavior.setState(BottomSheetBehavior.STATE_COLLAPSED);

        // Its own callback is detached too, so it does not run on a released helper
        assertTrue(f.helper.isExpanded());
    }

    @Test
    public void releaseTwiceIsHarmless() {
        Fixture f = new Fixture();
        f.helper.addCallback(new Recorder());

        f.helper.release();
        f.helper.release();

        assertFalse(f.helper.isExpanded());
    }
}
