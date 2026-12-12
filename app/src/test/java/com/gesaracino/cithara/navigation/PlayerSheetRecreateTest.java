package com.gesaracino.cithara.navigation;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.content.res.Configuration;
import android.os.Bundle;
import android.view.View;
import android.widget.FrameLayout;

import androidx.annotation.NonNull;
import androidx.coordinatorlayout.widget.CoordinatorLayout;
import androidx.fragment.app.FragmentActivity;

import com.gesaracino.cithara.viewmodel.MainViewModel;
import com.google.android.material.bottomsheet.BottomSheetBehavior;

import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.shadows.ShadowLooper;

import java.util.concurrent.TimeUnit;

/**
 * The full player stays open when the activity is recreated with another configuration: portrait to
 * landscape and back (the activity has other layouts, another peek height, and no bottom bar in
 * landscape). The activity here wires the sheet the way MainActivity does, in the same order, and
 * includes the two things that overwrote "expanded" on the device: the navigation listener (which
 * collapses an expanded sheet as it is added) and the login redirection (which peeks the sheet).
 * It checks the state the behavior really has, and that what the screen shows around the sheet
 * (the mini player's header, the bottom bar) matches it.
 */
@RunWith(RobolectricTestRunner.class)
public class PlayerSheetRecreateTest {

    public static class SheetActivity extends FragmentActivity {
        /** A late move of the sheet that is not the user's, to check the screen follows the real state. */
        static boolean collapseRightAfterRestore = false;

        PlayerSheetBehavior<View> behavior;
        BottomSheetHelper helper;
        View header;
        View bottomBar;
        FrameLayout sheet;
        boolean landscape;

        @Override
        protected void onCreate(Bundle savedInstanceState) {
            super.onCreate(savedInstanceState);
            landscape = getResources().getConfiguration().orientation == Configuration.ORIENTATION_LANDSCAPE;
            boolean restoreExpanded = BottomSheetHelper.wasExpanded(savedInstanceState);
            float density = getResources().getDisplayMetrics().density;

            CoordinatorLayout parent = new CoordinatorLayout(this);
            bottomBar = new View(this);
            bottomBar.setVisibility(landscape ? View.GONE : View.VISIBLE);
            parent.addView(bottomBar, new CoordinatorLayout.LayoutParams(
                    CoordinatorLayout.LayoutParams.MATCH_PARENT, (int) (56 * density)));

            sheet = new FrameLayout(this);
            header = new View(this);
            sheet.addView(header, new FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, (int) (56 * density)));
            behavior = new PlayerSheetBehavior<>();
            behavior.setHideable(false);
            behavior.setPeekHeight((int) ((landscape ? 56 : 104) * density));
            CoordinatorLayout.LayoutParams params = new CoordinatorLayout.LayoutParams(
                    CoordinatorLayout.LayoutParams.MATCH_PARENT, CoordinatorLayout.LayoutParams.MATCH_PARENT);
            params.setBehavior(behavior);
            parent.addView(sheet, params);
            setContentView(parent);

            // initBottomSheet(): the helper, MainActivity's callback, the delayed start-up check.
            helper = new BottomSheetHelper(behavior, sheet, getSupportFragmentManager());
            helper.addCallback(new BottomSheetBehavior.BottomSheetCallback() {
                @Override
                public void onStateChanged(@NonNull View view, int state) {
                    // (BottomSheetHelper.animate() moves the header of the player fragment, which is not here.)
                    if (state == BottomSheetBehavior.STATE_EXPANDED) {
                        header.setVisibility(View.GONE);
                        if (!landscape) bottomBar.setTranslationY(bottomBar.getHeight());
                    } else if (state == BottomSheetBehavior.STATE_COLLAPSED) {
                        header.setVisibility(View.VISIBLE);
                        if (!landscape) bottomBar.setTranslationY(0);
                    }
                }

                @Override
                public void onSlide(@NonNull View view, float slideOffset) {
                }
            });
            MainViewModel mainViewModel = org.mockito.Mockito.mock(MainViewModel.class);
            org.mockito.Mockito.when(mainViewModel.isQueueLoaded()).thenReturn(true);
            helper.checkAfterStateChanged(mainViewModel);

            // initNavigation(): the listener runs as it is added, for the destination that is current.
            if (behavior.getState() == BottomSheetBehavior.STATE_EXPANDED) behavior.setState(BottomSheetBehavior.STATE_COLLAPSED);

            // setupLoginRedirection() -> goFromLogin(): the sheet is peeked for a queue that is loaded.
            helper.setStateInPeek(true);

            // The last step of the start-up.
            if (restoreExpanded) helper.restoreExpanded();
            // The player fragment hides its header when it is created while the player is open.
            if (helper.isExpanded()) header.setVisibility(View.GONE);
            if (restoreExpanded && collapseRightAfterRestore) behavior.setState(BottomSheetBehavior.STATE_COLLAPSED);
        }

        @Override
        protected void onSaveInstanceState(@NonNull Bundle outState) {
            super.onSaveInstanceState(outState);
            helper.saveState(outState);
        }
    }

    private ActivityController<SheetActivity> controller;

    @After
    public void tearDown() {
        SheetActivity.collapseRightAfterRestore = false;
    }

    private static void settle() {
        ShadowLooper.idleMainLooper(2, TimeUnit.SECONDS);
    }

    private SheetActivity launch(String qualifiers) {
        RuntimeEnvironment.setQualifiers(qualifiers);
        controller = Robolectric.buildActivity(SheetActivity.class).setup();
        settle();
        return controller.get();
    }

    private SheetActivity rotateTo(String qualifiers) {
        RuntimeEnvironment.setQualifiers(qualifiers);
        controller.recreate();
        settle();
        return controller.get();
    }

    private static void assertOpen(SheetActivity activity) {
        assertEquals(BottomSheetBehavior.STATE_EXPANDED, activity.behavior.getState());
        assertTrue(activity.helper.isExpanded());
        // The mini player's header is gone, as it is for an open player, and the bottom bar slid away.
        assertEquals(View.GONE, activity.header.getVisibility());
        if (!activity.landscape) assertEquals(activity.bottomBar.getHeight(), (int) activity.bottomBar.getTranslationY());
        // The sheet fills the screen: its top is at the top of the coordinator.
        assertEquals(0, activity.sheet.getTop());
    }

    private static void assertMini(SheetActivity activity) {
        assertEquals(BottomSheetBehavior.STATE_COLLAPSED, activity.behavior.getState());
        assertFalse(activity.helper.isExpanded());
        assertEquals(View.VISIBLE, activity.header.getVisibility());
        if (!activity.landscape) assertEquals(0, (int) activity.bottomBar.getTranslationY());
    }

    @Test
    public void theOpenPlayerStaysOpenFromPortraitToLandscapeAndBack() {
        SheetActivity portrait = launch("w360dp-h640dp-port");
        portrait.helper.expand();
        settle();
        assertOpen(portrait);

        SheetActivity landscape = rotateTo("w640dp-h360dp-land");
        assertTrue(landscape.landscape);
        assertOpen(landscape);

        SheetActivity backInPortrait = rotateTo("w360dp-h640dp-port");
        assertFalse(backInPortrait.landscape);
        assertOpen(backInPortrait);
    }

    @Test
    public void theOpenPlayerStaysOpenWhenTheConfigurationChangesButNotTheOrientation() {
        SheetActivity before = launch("w360dp-h640dp-port");
        before.helper.expand();
        settle();

        // Dark mode, a font size: the activity is recreated in the same orientation.
        SheetActivity after = rotateTo("w360dp-h640dp-port-night");

        assertOpen(after);
    }

    @Test
    public void aStateThatStaysOpenForGoodAfterTheDelayedStartUpCheck() {
        launch("w360dp-h640dp-port").helper.expand();
        settle();

        SheetActivity landscape = rotateTo("w640dp-h360dp-land");
        // The check that shows the mini player 100 ms after start-up has had its time, twice over.
        ShadowLooper.idleMainLooper(1, TimeUnit.SECONDS);

        assertOpen(landscape);
    }

    @Test
    public void theMiniPlayerStaysTheMiniPlayerInBothDirections() {
        SheetActivity portrait = launch("w360dp-h640dp-port");
        assertMini(portrait);

        assertMini(rotateTo("w640dp-h360dp-land"));
        assertMini(rotateTo("w360dp-h640dp-port"));
    }

    @Test
    public void ifTheSheetIsMovedAwayRightAfterTheRestoreTheScreenFollowsTheSheet() {
        SheetActivity portrait = launch("w360dp-h640dp-port");
        portrait.helper.expand();
        settle();
        SheetActivity.collapseRightAfterRestore = true;

        SheetActivity landscape = rotateTo("w640dp-h360dp-land");

        // The sheet really is collapsed, so the mini player shows and the player is not called open.
        assertMini(landscape);
    }
}
