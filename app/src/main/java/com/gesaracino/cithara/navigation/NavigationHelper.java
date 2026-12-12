package com.gesaracino.cithara.navigation;

import android.content.res.Configuration;
import android.os.Build;
import android.view.MenuItem;
import android.view.View;
import android.view.Window;
import android.widget.FrameLayout;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.OptIn;
import androidx.appcompat.app.ActionBarDrawerToggle;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.view.WindowInsetsControllerCompat;
import androidx.drawerlayout.widget.DrawerLayout;
import androidx.fragment.app.Fragment;
import androidx.media3.common.util.UnstableApi;
import androidx.navigation.NavController;
import androidx.navigation.NavDestination;
import androidx.navigation.fragment.NavHostFragment;
import androidx.navigation.ui.NavigationUI;

import com.gesaracino.cithara.R;
import com.gesaracino.cithara.interfaces.ScrollToTop;
import com.gesaracino.cithara.ui.navigation.ScreenTransitions;
import com.gesaracino.cithara.util.Preferences;
import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.bottomnavigation.BottomNavigationView;
import com.google.android.material.bottomsheet.BottomSheetBehavior;
import com.google.android.material.navigation.NavigationView;

import org.jetbrains.annotations.Contract;

public class NavigationHelper {
    /* UI components */
    private BottomNavigationView bottomNavigationView;
    private FrameLayout bottomNavigationViewFrame;
    private DrawerLayout drawerLayout;

    /* Navigation components */
    private NavigationView navigationView;
    private NavHostFragment navHostFragment;
    private NavController navController;

    /* States that need to be remembered */
    // -- //

    /* Private constructor */
    public NavigationHelper(@NonNull BottomNavigationView bottomNavigationView,
                            @NonNull FrameLayout bottomNavigationViewFrame,
                            @NonNull DrawerLayout drawerLayout,
                            @NonNull NavigationView navigationView,
                            @NonNull NavHostFragment navHostFragment,
                            @NonNull NavController navController) {
        this.bottomNavigationView = bottomNavigationView;
        this.bottomNavigationViewFrame = bottomNavigationViewFrame;
        this.drawerLayout = drawerLayout;
        this.navigationView = navigationView;
        this.navHostFragment = navHostFragment;
        this.navController = navController;
    }

    public void syncWithBottomSheetBehavior(@NonNull BottomSheetBehavior<View> bottomSheetBehavior,
                                            @NonNull NavController navController) {
        navController.addOnDestinationChangedListener(
                (controller, destination, arguments) -> {
                    // React to the user clicking one of these on bottom-navbar/drawer
                    boolean isTarget = isTargetDestination(destination);
                    int currentState = bottomSheetBehavior.getState();

                    if (isTarget && currentState == BottomSheetBehavior.STATE_EXPANDED) {
                        bottomSheetBehavior.setState(BottomSheetBehavior.STATE_COLLAPSED);
                    }
                });

        NavigationUI.setupWithNavController(bottomNavigationView, navController);
        // After the setup above, which sets listeners of its own: one that ignores the reselection,
        // and one that opens the tab, which here tells the transitions first that the tab fades through.
        bottomNavigationView.setOnItemSelectedListener(this::onTabSelected);
        bottomNavigationView.setOnItemReselectedListener(item -> onTabReselected(item, bottomSheetBehavior));
        NavigationUI.setupWithNavController(navigationView, navController);
    }

    /** Choosing another tab: what the navigation component does, with the tab fading in instead of sliding. */
    private boolean onTabSelected(@NonNull MenuItem tab) {
        ScreenTransitions.prepareTabSwitch(getVisibleFragment(), tab.getItemId());
        boolean opened = NavigationUI.onNavDestinationSelected(tab, navController);
        if (!opened) ScreenTransitions.cancelPending();
        return opened;
    }

    /** The screen the navigation shows now, or null. */
    @Nullable
    public Fragment getVisibleFragment() {
        return navHostFragment.getChildFragmentManager().getPrimaryNavigationFragment();
    }

    /**
     * Tapping the tab that is already selected. The player is collapsed first when it is expanded,
     * as it is when the tab changes. Then it goes back to the tab's first screen if the tab shows
     * something deeper (an album opened from Home, the settings), or scrolls the first screen to
     * the top.
     */
    private void onTabReselected(@NonNull MenuItem tab, @NonNull BottomSheetBehavior<View> bottomSheetBehavior) {
        if (bottomSheetBehavior.getState() == BottomSheetBehavior.STATE_EXPANDED) {
            bottomSheetBehavior.setState(BottomSheetBehavior.STATE_COLLAPSED);
        }

        int tabDestinationId = tab.getItemId();
        NavDestination current = navController.getCurrentDestination();
        if (current == null) return;

        if (TabReselect.decide(current.getId(), tabDestinationId) == TabReselect.Action.SCROLL_TO_TOP) {
            Fragment visible = navHostFragment.getChildFragmentManager().getPrimaryNavigationFragment();
            if (visible instanceof ScrollToTop) ((ScrollToTop) visible).scrollToTop();
        } else {
            // The tab's first screen is not on the stack when the tab was left by another way: open it.
            if (!navController.popBackStack(tabDestinationId, false)) {
                NavigationUI.onNavDestinationSelected(tab, navController);
            }
        }
    }

    @Contract(pure = true)
    private static boolean isTargetDestination(NavDestination destination) {
        int destId = destination.getId();
        return destId == R.id.homeFragment ||
                destId == R.id.searchFragment ||
                destId == R.id.libraryFragment ||
                destId == R.id.downloadFragment ||
                destId == R.id.albumCatalogueFragment ||
                destId == R.id.artistCatalogueFragment ||
                destId == R.id.genreCatalogueFragment ||
                destId == R.id.playlistCatalogueFragment;
    }

    /*
    Clean public methods
    Removes the need to invoke the activity on the fragment
     */

    public void setBottomNavigationBarVisibility(boolean visible) {
        int visibility = visible
                ? View.VISIBLE
                : View.GONE;
        bottomNavigationView.setVisibility(visibility);
        bottomNavigationViewFrame.setVisibility(visibility);
    }

    public void setNavigationDrawerLock(boolean locked) {
        int mode = locked
                ? DrawerLayout.LOCK_MODE_LOCKED_CLOSED
                : DrawerLayout.LOCK_MODE_UNLOCKED;
        drawerLayout.setDrawerLockMode(mode);
    }

    public boolean isNavigationDrawerLocked() {
        return drawerLayout.getDrawerLockMode(navigationView) != DrawerLayout.LOCK_MODE_UNLOCKED;
    }

    @OptIn(markerClass = UnstableApi.class)
    public void toggleNavigationDrawerLockOnOrientationChange(
            AppCompatActivity activity) {

        int orientation = activity.getResources().getConfiguration().orientation;
        boolean isLandscape = orientation == Configuration.ORIENTATION_LANDSCAPE;

        setNavigationDrawerLock(!NavigationLayoutPolicy.decide(isLandscape,
                Preferences.getHideBottomNavbarOnPortrait(),
                Preferences.getEnableDrawerOnPortrait()).getDrawerUnlocked());
    }

    public void sethamburgerMenuIconOnToolbar(AppCompatActivity activity, MaterialToolbar toolbar) {

        int orientation = activity.getResources().getConfiguration().orientation;
        boolean isLandscape = orientation == Configuration.ORIENTATION_LANDSCAPE;

        // Portrait too when the side menu is on or the bottom bar is hidden: the menu then needs a visible button.
        if (NavigationLayoutPolicy.decide(isLandscape,
                Preferences.getHideBottomNavbarOnPortrait(),
                Preferences.getEnableDrawerOnPortrait()).getShowMenuButton()) {
            ActionBarDrawerToggle drawerToggle = new ActionBarDrawerToggle(
                    activity,
                    drawerLayout,
                    toolbar,
                    R.string.toolbar_navigation_drawer_open,
                    R.string.toolbar_navigation_drawer_closed
            );
            drawerLayout.addDrawerListener(drawerToggle);
            drawerToggle.syncState();
        }
    }

    /*
    All of these are the "backward compatible" changes that don't break the assumption
    that everything was defined on the activity and is gobally available
     */

    @NonNull
    public NavController getNavController() {
        return navController;
    }

    @NonNull
    public BottomNavigationView getBottomNavigationView() {
        return bottomNavigationView;
    }

    @NonNull
    public FrameLayout getBottomNavigationViewFrame() {
        return bottomNavigationViewFrame;
    }

    @NonNull
    public DrawerLayout getDrawerLayout() {
        return drawerLayout;
    }

    /*
    Auxiliar functions, could be moved somewhere else
     */

    @OptIn(markerClass = UnstableApi.class)
    public void setSystemBarsVisibility(AppCompatActivity activity, boolean visibility) {
        WindowInsetsControllerCompat insetsController;
        Window window = activity.getWindow();
        View decorView = window.getDecorView();
        insetsController = new WindowInsetsControllerCompat(window, decorView);

        if (visibility) {
            insetsController.show(WindowInsetsCompat.Type.navigationBars());
            insetsController.show(WindowInsetsCompat.Type.statusBars());
            insetsController.setSystemBarsBehavior(
                    WindowInsetsControllerCompat.BEHAVIOR_DEFAULT);
        } else {
            insetsController.hide(WindowInsetsCompat.Type.navigationBars());
            insetsController.hide(WindowInsetsCompat.Type.statusBars());
            insetsController.setSystemBarsBehavior(
                    WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
        }
    }
}
