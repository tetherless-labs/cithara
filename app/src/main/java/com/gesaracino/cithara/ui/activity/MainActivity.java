package com.gesaracino.cithara.ui.activity;

import static com.gesaracino.cithara.navigation.ManualEdgeToEdgeKt.setUpEdgeToEdge;

import android.content.Intent;
import android.content.res.Configuration;
import android.net.Uri;
import android.os.Bundle;
import android.os.Parcel;
import android.text.TextUtils;
import android.util.Log;
import android.view.View;
import android.widget.FrameLayout;

import androidx.activity.OnBackPressedCallback;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.graphics.Insets;
import androidx.core.splashscreen.SplashScreen;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.drawerlayout.widget.DrawerLayout;
import androidx.fragment.app.FragmentManager;
import androidx.lifecycle.Lifecycle;
import androidx.lifecycle.ViewModelProvider;
import androidx.media3.common.MediaItem;
import androidx.media3.common.MediaMetadata;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.Player;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.session.MediaBrowser;
import androidx.navigation.NavController;
import androidx.navigation.NavOptions;
import androidx.navigation.fragment.NavHostFragment;

import com.gesaracino.cithara.R;
import com.gesaracino.cithara.diagnostics.ServerLog;
import com.gesaracino.cithara.databinding.ActivityMainBinding;
import com.gesaracino.cithara.helper.ThemeHelper;
import com.gesaracino.cithara.core.network.NetworkGraph;
import com.gesaracino.cithara.library.LibraryGraph;
import com.gesaracino.cithara.ui.fragment.OfflineChipFeed;
import com.gesaracino.cithara.ui.offline.OfflineStatusAnnouncer;
import com.gesaracino.cithara.navigation.NavigationController;
import com.gesaracino.cithara.navigation.NavigationHelper;
import com.gesaracino.cithara.service.MediaManager;
import com.gesaracino.cithara.ui.activity.base.BaseActivity;
import com.gesaracino.cithara.navigation.BottomSheetController;
import com.gesaracino.cithara.navigation.BottomSheetHelper;
import com.gesaracino.cithara.ui.dialog.ConnectionAlertDialog;
import com.gesaracino.cithara.ui.fragment.PlayerBottomSheetFragment;
import com.gesaracino.cithara.ui.fragment.SettingsFragment;
import com.gesaracino.cithara.service.QueueSnapshot;
import com.gesaracino.cithara.ui.feedback.ActionFeedback;
import com.gesaracino.cithara.ui.feedback.BackgroundStopNotice;
import com.gesaracino.cithara.ui.settings.BackgroundPlayback;
import com.gesaracino.cithara.ui.navigation.ScreenTransitions;
import com.gesaracino.cithara.util.AssetLinkNavigator;
import com.gesaracino.cithara.util.AppShortcuts;
import com.gesaracino.cithara.util.AssetLinkUtil;
import com.gesaracino.cithara.util.Constants;
import com.gesaracino.cithara.util.DownloadGate;
import com.gesaracino.cithara.util.DownloadStorage;
import com.gesaracino.cithara.util.DownloadUtil;
import com.gesaracino.cithara.util.AlbumArtistBackfill;
import com.gesaracino.cithara.util.DownloadRepair;
import com.gesaracino.cithara.repository.PlaylistRepository;
import com.gesaracino.cithara.util.ConnectionUtil;
import com.gesaracino.cithara.util.Preferences;
import com.gesaracino.cithara.viewmodel.MainViewModel;
import com.gesaracino.cithara.viewmodel.RatingViewModel;
import com.gesaracino.cithara.util.FavoriteRegistry;
import com.google.android.material.bottomnavigation.BottomNavigationView;
import com.google.android.material.bottomsheet.BottomSheetBehavior;
import com.google.android.material.navigation.NavigationView;
import com.google.common.util.concurrent.ListenableFuture;
import com.google.common.util.concurrent.MoreExecutors;

import java.util.Arrays;
import java.util.Objects;
import java.util.concurrent.ExecutionException;

@UnstableApi
public class MainActivity extends BaseActivity implements ActionFeedback.OverlayOwner {
    private static final String TAG = "MainActivityLogs";

    public ActivityMainBinding bind;
    private MainViewModel mainViewModel;

    private FragmentManager fragmentManager;
    private NavHostFragment navHostFragment;
    private BottomNavigationView bottomNavigationView;
    private FrameLayout bottomNavigationViewFrame;
    private DrawerLayout drawerLayout;
    private NavigationView navigationView;
    public NavController navController;
    private NavigationController navigationController;
    private BottomSheetController bottomSheetController;
    public BottomSheetBehavior bottomSheetBehavior;
    private BottomSheetBehavior.BottomSheetCallback backPressedSheetCallback;
    private boolean isLandscape = false;
    // Height in px of the system navigation bar when it is on screen, from the last window insets.
    private int systemBarsBottomInset = 0;
    // The full player was open when this activity was destroyed (rotation, dark mode, font size): it is opened again.
    private boolean restorePlayerExpanded = false;
    // "Queue replaced · Undo", for what the user starts from a screen while a queue is playing.
    private final MediaManager.QueueReplacedListener queueReplacedListener = this::announceQueueReplaced;
    private AssetLinkNavigator assetLinkNavigator;
    private AssetLinkUtil.AssetLink pendingAssetLink;

    private Intent pendingDownloadPlaybackIntent;
    private boolean pendingOpenNowPlaying = false;

    public ActivityMainBinding getBinding() {
        return bind;
    }

    @Override
    public boolean dispatchKeyEvent(android.view.KeyEvent event) {
        if (com.gesaracino.cithara.lan.LanRemoteVolume.dispatch(event)) return true;
        return super.dispatchKeyEvent(event);
    }

    // #688: Deep navigation accumulates fragment + back-stack state in the saved
    // instance Bundle. When the activity is stopped (app sent to background) the
    // platform persists it over a Binder transaction that throws
    // TransactionTooLargeException once it passes the buffer limit (~1MB), crashing
    // the app on background. Cap it: if the saved state is dangerously large, drop the
    // restorable fragment state so backgrounding can never crash — worst case the app
    // reopens at the start destination instead of dying.
    private static final int MAX_SAVED_STATE_BYTES = 400 * 1024;

    @Override
    protected void onSaveInstanceState(@NonNull Bundle outState) {
        super.onSaveInstanceState(outState);
        if (bottomSheetController != null) bottomSheetController.saveState(outState);

        Parcel parcel = Parcel.obtain();
        try {
            parcel.writeBundle(outState);
            int size = parcel.dataSize();
            if (size > MAX_SAVED_STATE_BYTES) {
                Log.w(TAG, "Saved instance state is " + size + " bytes (limit "
                        + MAX_SAVED_STATE_BYTES + "); clearing it to avoid TransactionTooLargeException on background (#688)");
                outState.clear();
            }
        } finally {
            parcel.recycle();
        }
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        SplashScreen.installSplashScreen(this);

        setUpEdgeToEdge(this);
        fixUpEdgeToEdge();
        // Before the super call, so the screens the fragment manager brings back get their transitions too.
        getSupportFragmentManager().registerFragmentLifecycleCallbacks(ScreenTransitions.callbacks(), true);
        super.onCreate(savedInstanceState);

        bind = ActivityMainBinding.inflate(getLayoutInflater());
        View view = bind.getRoot();
        setContentView(view);

        mainViewModel = new ViewModelProvider(this).get(MainViewModel.class);
        showRatingFailures();
        // A refused rating and a conflicting play queue are said once, wherever the person is (OUX-3.09).
        attentionMessages = com.gesaracino.cithara.ui.feedback.AttentionPrompts.attach(this);
        // A song that did not play is told once, with Retry (the service publishes the notice).
        com.gesaracino.cithara.ui.feedback.PlaybackFailurePopup.attach(this);
        initConnectionNotices(view);
        com.gesaracino.cithara.ui.feedback.PlaybackSyncNoticeViewModel playbackNotice =
                new ViewModelProvider(this).get(com.gesaracino.cithara.ui.feedback.PlaybackSyncNoticeViewModel.class);
        playbackNotice.getWaiting().observe(this, waiting -> {
            if (Boolean.TRUE.equals(waiting) && playbackNotice.takeNotice())
                ActionFeedback.showStatus(this, R.string.playback_changes_saved_for_sync);
        });
        assetLinkNavigator = new AssetLinkNavigator(this);
        // Play edition after the trial: a play or download attempt asks for the unlock dialog.
        com.gesaracino.cithara.util.LockedPrompt.INSTANCE.getRequests().observe(this, unused -> {
            if (com.gesaracino.cithara.util.LockedPrompt.consume()) {
                com.gesaracino.cithara.util.TrialEndedNotice.cancel(this);
                com.gesaracino.cithara.ui.dialog.UnlockPromptDialog.show(this);
            }
        });

        isLandscape = (getResources().getConfiguration().orientation == Configuration.ORIENTATION_LANDSCAPE);
        restorePlayerExpanded = BottomSheetHelper.wasExpanded(savedInstanceState);

        MediaManager.setQueueReplacedListener(queueReplacedListener);
        askLocalNetworkPermissionForActiveServer();
        init();
        setupLoginRedirection(savedInstanceState != null);
        // Last of everything that moves the sheet at start-up. init() adds the navigation listener,
        // which collapses an expanded sheet as it is added, and the login redirection above peeks the
        // sheet (setBottomSheetInPeek): asked before them, "expanded" was overwritten by "collapsed"
        // while the screen was told it was expanded. This also cancels the delayed start-up check.
        if (restorePlayerExpanded) bottomSheetController.restoreExpanded();
        toggleNavigationDrawerLockOnOrientationChange();
        checkConnectionType(savedInstanceState == null);

        DownloadRepair.repairIfNeeded(this);
        AlbumArtistBackfill.backfillIfNeeded();

        maybeSchedulePlaybackIntent(getIntent());
        setupLoginActivity(savedInstanceState);

        // Once per cold start, for a signed-in user only. The notice itself is Android 11 and later.
        if (savedInstanceState == null && isUserAuthenticated()) {
            BackgroundStopNotice.maybeShow(this, this::openBackgroundPlaybackSettings);
        }
    }

    /**
     * The one place that reports saved or refused ratings (SYNC-005): the rating dialog is
     * already closed when the answer comes, and it opens from many screens. The view model hands
     * each message out once, so none is shown twice or comes back after a rotation.
     */
    private void showRatingFailures() {
        RatingViewModel ratingViewModel = new ViewModelProvider(this).get(RatingViewModel.class);
        ratingViewModel.getFailureWaiting().observe(this, waiting -> {
            int message;
            while ((message = ratingViewModel.takeFailureMessage()) != 0) {
                ActionFeedback.show(this, message);
            }
        });
    }

    /**
     * What a screen reader is told when the connection changes, once for the whole app: "Offline",
     * "Server problem" or "Sign in needed" for each change into a non-online status, and "Back
     * online" when the app leaves offline mode (not for a server switch). The first value, and so
     * a rotation, only sets the starting point. Sighted users see the offline chip disappear.
     */
    private void initConnectionNotices(@NonNull View announceOn) {
        OfflineStatusAnnouncer.attach(this, OfflineChipFeed.getShared().chip(),
                message -> {
                    announceOn.announceForAccessibility(getString(message));
                    return kotlin.Unit.INSTANCE;
                });
    }

    /** "Queue replaced" with Undo for songs, alone for a radio station or a podcast episode. */
    private void announceQueueReplaced(@NonNull QueueSnapshot.Replacement replacement) {
        ActionFeedback.queueReplaced(this, replacement,
                previous -> MediaManager.restoreQueue(getMediaBrowserListenableFuture(), previous));
    }

    /** Opens Settings on the Playback page, at the Background playback row. */
    private void openBackgroundPlaybackSettings() {
        if (navController == null || navController.getCurrentDestination() == null
                || navController.getCurrentDestination().getId() == R.id.settingsFragment) return;
        navController.navigate(R.id.settingsFragment, SettingsFragment.openPageArguments(
                BackgroundPlayback.PAGE_KEY,
                getString(R.string.settings_page_playback_title),
                BackgroundPlayback.KEY));
    }

    /** Opens Settings on the Downloads page, at the Download storage row. */
    public void openDownloadStorageSettings() {
        if (navController == null || navController.getCurrentDestination() == null
                || navController.getCurrentDestination().getId() == R.id.settingsFragment) return;
        navController.navigate(R.id.settingsFragment, SettingsFragment.openPageArguments(
                DownloadStorage.SETTINGS_PAGE_KEY,
                getString(R.string.settings_page_downloads_title),
                DownloadStorage.SETTINGS_ROW_KEY));
    }

    /** Opens the list of changes waiting to sync (from the offline sheet and the Settings account card). */
    public void openPendingChanges() {
        if (navController == null || navController.getCurrentDestination() == null
                || navController.getCurrentDestination().getId() == R.id.pendingChangesFragment) return;
        navController.navigate(R.id.pendingChangesFragment);
    }

    @Override
    protected void onStart() {
        super.onStart();
        // A "Cithara is locked" notice left over from before a purchase has nothing left to say.
        if (com.gesaracino.cithara.util.AppAccess.isPlaybackAllowed())
            com.gesaracino.cithara.util.TrialEndedNotice.cancel(this);
        DownloadUtil.queueDeferredDownloads();
        // Holds the downloads that must wait (offline, sign-in needed, Wi-Fi only on a metered network) and
        // lets them go; also picks up songs that were waiting when the process ended.
        DownloadGate.start(this);
        pingServer();
        initService();
        consumePendingPlaybackIntent();
        consumePendingNowPlayingIntent();
    }

    @Override
    protected void onResume() {
        super.onResume();
        // onStart already pinged; this one only picks up a ping that was deferred behind the
        // local-network permission request, which is answered before onResume.
        if (ConnectionUtil.isPingDeferred()) pingServer();
        toggleNavigationDrawerLockOnOrientationChange();
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, @NonNull String[] permissions, @NonNull int[] grantResults) {
        boolean wasOpen = isLocalNetworkRequestOpen();
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        // On Android 17 a request the user denied for good is answered with no prompt, after onResume.
        if (wasOpen && !isLocalNetworkRequestOpen() && getLifecycle().getCurrentState().isAtLeast(Lifecycle.State.RESUMED)) pingServer();
    }

    // Shows the messages that need the person one after the other (OUX-3.09); connection notices wait for them.
    private com.gesaracino.cithara.ui.feedback.AttentionMessagePresenter attentionMessages;

    /** Keeps a connection notice for after the attention messages; false when none is on screen or waiting. */
    public boolean deferStatus(@NonNull CharSequence message) {
        return attentionMessages != null && attentionMessages.status(message);
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (attentionMessages != null) attentionMessages.destroy();
        if (isFinishing()) PlaylistRepository.resetKeptSync();
        if (!isChangingConfigurations()) ConnectionUtil.expirePingDeferral();
        MediaManager.clearQueueReplacedListener(queueReplacedListener);
        // The sheet's behavior can still be settling: detach our callbacks first so its last
        // state change does not reach this destroyed activity.
        if (bottomSheetController != null) bottomSheetController.release();
        if (bottomSheetBehavior != null) {
            bottomSheetBehavior.removeBottomSheetCallback(bottomSheetCallback);
            if (backPressedSheetCallback != null) {
                bottomSheetBehavior.removeBottomSheetCallback(backPressedSheetCallback);
            }
        }
        bind = null;
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        maybeSchedulePlaybackIntent(intent);
        consumePendingPlaybackIntent();
        consumePendingNowPlayingIntent();
    }

    public void init() {
        initBottomSheet();
        initNavigation();
        initBackPressedDispatcher();
    }

    private void setupLoginRedirection(boolean restored) {
        boolean restoredOnLogin = restored
                && navigationController.getNavController().getCurrentDestination() != null
                && navigationController.getNavController().getCurrentDestination().getId() == R.id.loginFragment;
        boolean hasCredentials = Preferences.getPassword() != null
                || (Preferences.getToken() != null && Preferences.getSalt() != null);

        if (restoredOnLogin) {
            hideBottomBarAndPlayer();
        } else if (hasCredentials) {
            goFromLogin();
        } else {
            goToLogin();
        }
    }

    private void initNavigation() {
        // We link the nav_graph.xml with our navigationController
        NavHostFragment navHostFragment = (NavHostFragment) this
                .getSupportFragmentManager()
                .findFragmentById(R.id.nav_host_fragment);
        navController = Objects.requireNonNull(navHostFragment).getNavController();
        /*
        navController is currently global since some legacy code still invokes it directly
        the MainActivity methods that use it must be converted to NavigationHelper methods
        */

        // Helper
        NavigationHelper navigationHelper =
                new NavigationHelper(
                        findViewById(R.id.bottom_navigation),
                        findViewById(R.id.bottom_navigation_frame),
                        findViewById(R.id.drawer_layout),
                        findViewById(R.id.nav_view),
                        navHostFragment,
                        navController
                );

        // Controller
        navigationController = new NavigationController(navigationHelper);
        navigationController.syncWithBottomSheetBehavior(bottomSheetBehavior, navController);
    }

    public NavigationController getNavigationController() {
        return navigationController;
    }

    private void initBottomSheet() {
        FragmentManager fragmentManager = getSupportFragmentManager();
        View bottomSheetView = findViewById(R.id.player_bottom_sheet);
        bottomSheetBehavior = BottomSheetBehavior.from(bottomSheetView);
        /*
        bottomSheetBehavior is currently global since some legacy code still invokes it directly
        the MainActivity methods that use it must be converted to BottomSheetHelper methods
        */

        // Helper
        BottomSheetHelper bottomSheetHelper =
                new BottomSheetHelper(
                        bottomSheetBehavior,
                        bottomSheetView,
                        fragmentManager
                );

        // Controller
        bottomSheetController = new BottomSheetController(bottomSheetHelper);
        bottomSheetController.addCallback(bottomSheetCallback);
        bottomSheetController.replaceFragment(R.id.player_bottom_sheet);
        bottomSheetController.checkAfterStateChanged(mainViewModel, () -> {
            PlayerBottomSheetFragment player = (PlayerBottomSheetFragment) getSupportFragmentManager()
                    .findFragmentByTag("PlayerBottomSheet");
            return player != null && player.hasConflictOnlyHeader();
        });
    }

    public void initBackPressedDispatcher() {
        OnBackPressedCallback callback = new OnBackPressedCallback(bottomSheetBehavior.getState() == BottomSheetBehavior.STATE_EXPANDED) {
            @Override
            public void handleOnBackPressed() {
                collapseBottomSheetDelayed();
            }
        };
        getOnBackPressedDispatcher().addCallback(this, callback);
        if (backPressedSheetCallback != null) {
            bottomSheetBehavior.removeBottomSheetCallback(backPressedSheetCallback);
        }
        backPressedSheetCallback = new BottomSheetBehavior.BottomSheetCallback() {
            @Override
            public void onStateChanged(@NonNull View bottomSheet, int newState) {
                callback.setEnabled(newState == BottomSheetBehavior.STATE_EXPANDED);
            }
            @Override
            public void onSlide(@NonNull View bottomSheet, float slideOffset) { }
        };
        bottomSheetBehavior.addBottomSheetCallback(backPressedSheetCallback);
    }

    public BottomSheetController getBottomSheetController() {
        return bottomSheetController;
    }

    public void setBottomSheetInPeek(Boolean isVisible) {
        bottomSheetController.setStateInPeek(isVisible);
    }

    public boolean showPlayerEntryForQueueConflict() {
        if (isUserAuthenticated() && bottomSheetBehavior.getState() == BottomSheetBehavior.STATE_HIDDEN) {
            setBottomSheetInPeek(true);
            return true;
        }
        return false;
    }

    /**
     * The "Review" of the message about a play queue that conflicts with the server's: the player opens over the
     * screen with its queue sheet, where the choice (Keep this device or Keep server copy) is.
     */
    public void reviewQueueConflict() {
        if (isFinishing() || isDestroyed() || bind == null || bottomSheetBehavior == null) return;
        PlayerBottomSheetFragment player = (PlayerBottomSheetFragment) getSupportFragmentManager().findFragmentByTag("PlayerBottomSheet");
        if (player == null) return;
        showPlayerEntryForQueueConflict();
        expandBottomSheet();
        player.goToQueuePage();
    }

    public void setBottomSheetVisibility(boolean visibility) {
        bottomSheetController.setVisibility(visibility);
    }

    // While a sheet covers the whole screen (Up next), the messages of ActionFeedback go into it.
    @Nullable
    private ActionFeedback.OverlayHost feedbackOverlay;

    @Override
    @Nullable
    public ActionFeedback.OverlayHost getFeedbackOverlay() {
        return feedbackOverlay;
    }

    public void setFeedbackOverlay(@NonNull ActionFeedback.OverlayHost host) {
        feedbackOverlay = host;
    }

    /** Clears {@code host} only if it is still the one set, so a newer sheet keeps its place. */
    public void clearFeedbackOverlay(@NonNull ActionFeedback.OverlayHost host) {
        if (feedbackOverlay == host) feedbackOverlay = null;
    }

    @Nullable
    public View getSnackbarAnchor() {
        int state = bottomSheetBehavior.getState();
        if (bind.playerBottomSheet.getVisibility() == View.VISIBLE && state == BottomSheetBehavior.STATE_COLLAPSED) {
            return bind.playerBottomSheet;
        }
        if (state != BottomSheetBehavior.STATE_EXPANDED && !isLandscape && bind.bottomNavigation.getVisibility() == View.VISIBLE) {
            return bind.bottomNavigation;
        }
        return null;
    }

    public void collapseBottomSheetDelayed() {
        bottomSheetController.collapseDelayed();
    }

    public void expandBottomSheet() {
        if (isFinishing() || isDestroyed()) return;
        if (bottomSheetController != null) {
            bottomSheetController.expand();
        }
    }

    public boolean isBottomSheetExpanded() {
        return bottomSheetController != null && bottomSheetController.isExpanded();
    }

    public void setBottomSheetDraggableState(Boolean isDraggable) {
        bottomSheetController.setDraggable(isDraggable);
    }

    private final BottomSheetBehavior.BottomSheetCallback bottomSheetCallback =
            new BottomSheetBehavior.BottomSheetCallback() {
                int navigationHeight;

                @Override
                public void onStateChanged(@NonNull View view, int state) {
                    if (bind == null) return; // destroyed while the sheet was settling
                    PlayerBottomSheetFragment playerBottomSheetFragment = (PlayerBottomSheetFragment) getSupportFragmentManager().findFragmentByTag("PlayerBottomSheet");

                    switch (state) {
                        case BottomSheetBehavior.STATE_HIDDEN:
                            // Reached only from code (PlayerSheetBehavior is hideable only while hiding, so a swipe can no longer clear the queue)
                            resetMusicSession(); // I can't put the callback inside BottomSheetHelper because of this line
                            break;
                        case BottomSheetBehavior.STATE_COLLAPSED:
                            animateBottomSheet(0.0f);
                            if (!isLandscape) {
                                animateBottomNavigation(0.0f, navigationHeight);
                            }
                            if (playerBottomSheetFragment != null)
                                playerBottomSheetFragment.goBackToFirstPage();
                            break;
                        case BottomSheetBehavior.STATE_EXPANDED:
                            animateBottomSheet(1.0f);
                            if (!isLandscape) {
                                animateBottomNavigation(1.0f, navigationHeight);
                            }
                            break;
                        case BottomSheetBehavior.STATE_SETTLING:
                        case BottomSheetBehavior.STATE_DRAGGING:
                        case BottomSheetBehavior.STATE_HALF_EXPANDED:
                            break;
                    }
                }

                @Override
                public void onSlide(@NonNull View view, float slideOffset) {
                    if (bind == null) return;
                    animateBottomSheet(slideOffset);
                    if (!isLandscape) {
                         animateBottomNavigation(slideOffset, navigationHeight);
                    }
                }
            };

    private void animateBottomSheet(float slideOffset) {
        bottomSheetController.animate(slideOffset);
    }

    private void animateBottomNavigation(float slideOffset, int navigationHeight) {
        if (slideOffset < 0 || bind == null) return;

        if (navigationHeight == 0) {
            navigationHeight = bind.bottomNavigation.getHeight();
        }

        float slideY = navigationHeight - navigationHeight * (1 - slideOffset);

        bind.bottomNavigation.setTranslationY(slideY);
    }

    public void setBottomNavigationBarVisibility(boolean visibility) {
        navigationController.setNavbarVisibility(visibility);
    }

    public void toggleBottomNavigationBarVisibilityOnOrientationChange() {
        float displayDensity = getResources().getDisplayMetrics().density;
        // Ignore orientation change, bottom navbar always hidden
        if (Preferences.getHideBottomNavbarOnPortrait()) {
            navigationController.setNavbarVisibility(false);
            // In portrait the system navigation bar stays on screen, under the sheet (the sheet's
            // bottom is the screen's bottom). The peek is measured from there, so it must also cover
            // the bar, or the player's chips show below the mini player.
            bottomSheetController.setPeekHeight(56, displayDensity, isLandscape ? 0 : systemBarsBottomInset);
            navigationController.setSystemBarsVisibility(this, !isLandscape);
            return;
        }

        if (!isLandscape) {
            // Show app navbar + show system bars
            bottomSheetController.setPeekHeight(104, displayDensity);
            navigationController.setNavbarVisibility(true);
            navigationController.setSystemBarsVisibility(this, true);
        } else {
            // Hide app navbar + hide system bars
            bottomSheetController.setPeekHeight(56, displayDensity);
            navigationController.setNavbarVisibility(false);
            navigationController.setSystemBarsVisibility(this, false);
        }
    }

    public void setNavigationDrawerLock(boolean locked) {
        navigationController.setDrawerLock(locked);
    }

    public boolean isNavigationDrawerLocked() {
        return navigationController.isNavigationDrawerLocked();
    }

    public void toggleNavigationDrawerLockOnOrientationChange() {
        navigationController.toggleDrawerLockOnOrientation(this);
    }

    public void setSystemBarsVisibility(boolean visibility) {
        navigationController.setSystemBarsVisibility(this, visibility);
    }

    /*
    There are only 4 init functions that must exist up to here
    1. init()
    2. initNavigation()
    3. initBottomSheet()
    4. bottomSheetCallback = new BottomSheetBehavior.BottomSheetCallback() { ... }
     */

    private void initService() {
        MediaManager.check(getMediaBrowserListenableFuture());

        getMediaBrowserListenableFuture().addListener(() -> {
            try {
                getMediaBrowserListenableFuture().get().addListener(new Player.Listener() {
                    @Override
                    public void onIsPlayingChanged(boolean isPlaying) {
                        if (isPlaying && bottomSheetBehavior.getState() == BottomSheetBehavior.STATE_HIDDEN) {
                            setBottomSheetInPeek(true);
                        }
                    }
                });
                // If a session is already active on (re)connect — e.g. radio still playing after
                // the app was swiped away — peek the bar. Radio isn't persisted to the queue DB,
                // so the queue-count check (isQueueLoaded) misses it on reopen. onIsPlayingChanged
                // also won't fire here since playback didn't change state.
                if (getMediaBrowserListenableFuture().get().getCurrentMediaItem() != null
                        && bottomSheetBehavior.getState() == BottomSheetBehavior.STATE_HIDDEN) {
                    setBottomSheetInPeek(true);
                }
            } catch (ExecutionException | InterruptedException e) {
                e.printStackTrace();
            }
        }, MoreExecutors.directExecutor());
    }

    private void goToLogin() {
        hideBottomBarAndPlayer();

        NavController nc = navigationController.getNavController();
        ScreenTransitions.prepareCut(navigationController.getVisibleFragment(), R.id.loginFragment);
        nc.navigate(R.id.loginFragment, null,
                new NavOptions.Builder().setPopUpTo(nc.getGraph().getId(), true).build());
    }

    private void hideBottomBarAndPlayer() {
        bottomSheetBehavior.setState(BottomSheetBehavior.STATE_HIDDEN);
        setBottomNavigationBarVisibility(false);
        setBottomSheetVisibility(false);
    }

    private void goToHome() {
        setBottomNavigationBarVisibility(true);

        NavController nc = navigationController.getNavController();
        int id = nc.getCurrentDestination().getId();

        // The first screen at start and the one after the login do not move.
        if (id == R.id.landingFragment || id == R.id.loginFragment) {
            ScreenTransitions.prepareCut(navigationController.getVisibleFragment(), R.id.homeFragment);
        }
        if (id == R.id.landingFragment) {
            nc.navigate(R.id.action_landingFragment_to_homeFragment);
        } else if (id == R.id.loginFragment) {
            nc.navigate(R.id.action_loginFragment_to_homeFragment);
        }
    }

    public void goFromLogin() {
        setBottomSheetInPeek(mainViewModel.isQueueLoaded());
        new PlaylistRepository().syncKeptPlaylists(getApplicationContext());
        LibraryGraph.requestFavoriteFlush();
        goToHome();
        consumePendingAssetLink();
        consumePendingNowPlayingIntent();
    }

    public void openAssetLink(@NonNull AssetLinkUtil.AssetLink assetLink) {
        openAssetLink(assetLink, true);
    }

    public void openAssetLink(@NonNull AssetLinkUtil.AssetLink assetLink, boolean collapsePlayer) {
        if (!isUserAuthenticated()) {
            pendingAssetLink = assetLink;
            return;
        }
        if (collapsePlayer) {
            setBottomSheetInPeek(true);
        }
        if (assetLinkNavigator != null) {
            assetLinkNavigator.open(assetLink);
        }
    }

    public void quit() {
        com.gesaracino.cithara.lan.LanRemoteSession.disconnect();
        stopService(new Intent(this, com.gesaracino.cithara.lan.LanReceiverService.class));
        // resetUserSession clears the server preference, so capture the server being left first:
        // the reset clears that server's saved queue, not another's.
        final String leavingServer = com.gesaracino.cithara.library.server.ActiveServer.current();
        resetUserSession();
        resetMusicSession(leavingServer);
        resetViewModel();
        goToLogin();
    }

    private void resetUserSession() {
        FavoriteRegistry.clear();

        PlaylistRepository.resetKeptSync();
        Preferences.setSessionUnverified(false);
        Preferences.setServerId(null);
        Preferences.setSalt(null);
        Preferences.setToken(null);
        Preferences.setPassword(null);
        Preferences.setServer(null);
        Preferences.setUser(null);
        Preferences.setClientCert(null);
        Preferences.setCustomHeaders(null);
        // The server log belongs to the account: signing out deletes it.
        ServerLog.clear();
        // Global preferences (playback speed, skip silence, data saving, starred sync) belong to the
        // device, not to the account: signing out or switching server leaves them as the user set them.
    }

    /** Resets the music session and clears the saved queue of the active server. */
    private void resetMusicSession() {
        resetMusicSession(com.gesaracino.cithara.library.server.ActiveServer.current());
    }

    private void resetMusicSession(@Nullable String serverId) {
        com.gesaracino.cithara.lan.LanRemoteSession.disconnect();
        MediaManager.reset(getMediaBrowserListenableFuture(), serverId);
    }

    private void hideMusicSession() {
        MediaManager.hide(getMediaBrowserListenableFuture());
    }

    private void resetViewModel() {
        this.getViewModelStore().clear();
    }

    // CONNECTION

    /**
     * A signed-in user on a server on the local network is asked for "Nearby devices" here, in context,
     * once when the activity is created. The first ping waits for the answer (see {@link #pingServer()}
     * and {@link #onRequestPermissionsResult}). A public server is never asked.
     */
    private void askLocalNetworkPermissionForActiveServer() {
        if (Preferences.getToken() == null && Preferences.getPassword() == null) return;
        requestLocalNetworkPermissionIfNeeded(Arrays.asList(Preferences.getServer()));
    }

    private void pingServer() {
        if (Preferences.getToken() == null && Preferences.getPassword() == null) return;
        if (isLocalNetworkRequestOpen()) {
            ConnectionUtil.deferPing();
            return;
        }

        ConnectionUtil.markPingIssued();
        ConnectionUtil.endPingDeferral();

        // A session opened offline waits until the device has a network: a failed ping without one
        // says nothing about the server.
        if (Preferences.isSessionUnverified() && !NetworkGraph.isDeviceConnected()) {
            ConnectionUtil.markPingAnswered();
            return;
        }

        // A failed ping needs no answer here: it is recorded as the server's reachability, which the
        // Offline chip and its sheet show.
        mainViewModel.ping().observe(this, subsonicResponse -> {
            ConnectionUtil.markPingAnswered();
        });
    }

    private void checkConnectionType(boolean firstStart) {
        // The setting decides whether it shows; the transport comes from the connectivity snapshot.
        ConnectionAlertDialog.showIfNeeded(getSupportFragmentManager(), Preferences.isWifiOnly(),
                NetworkGraph.connectivitySnapshot(), firstStart);
    }

    private void maybeSchedulePlaybackIntent(Intent intent) {
        if (intent == null) return;
        if (Constants.ACTION_OPEN_NOW_PLAYING.equals(intent.getAction())) {
            pendingOpenNowPlaying = true;
            intent.setAction(null);
        }
        if (Constants.ACTION_PLAY_EXTERNAL_DOWNLOAD.equals(intent.getAction())
                || intent.hasExtra(Constants.EXTRA_DOWNLOAD_URI)) {
            pendingDownloadPlaybackIntent = new Intent(intent);
        }
        handleAssetLinkIntent(intent);
    }

    private void consumePendingPlaybackIntent() {
        if (pendingDownloadPlaybackIntent == null) return;
        Intent intent = pendingDownloadPlaybackIntent;
        pendingDownloadPlaybackIntent = null;
        playDownloadedMedia(intent);
    }

    private void consumePendingNowPlayingIntent() {
        if (!pendingOpenNowPlaying) return;
        if (!isUserAuthenticated()) return;
        pendingOpenNowPlaying = false;
        if (navController != null && navController.getCurrentDestination() != null
                && navController.getCurrentDestination().getId() == R.id.settingsFragment) {
            navController.popBackStack(R.id.settingsFragment, true);
        }
        expandNowPlaying();
    }

    /** The id of the media item playing now (the song id for a song), or null when there is none or the player is not connected yet. */
    @Nullable
    public String getCurrentMediaId() {
        ListenableFuture<MediaBrowser> future = getMediaBrowserListenableFuture();
        if (future == null || !future.isDone()) return null;
        try {
            MediaItem item = future.get().getCurrentMediaItem();
            return item != null ? item.mediaId : null;
        } catch (ExecutionException | InterruptedException | java.util.concurrent.CancellationException e) {
            return null;
        }
    }

    /** Opens the full player, as the media notification does. */
    public void expandNowPlaying() {
        View bottomSheetView = findViewById(R.id.player_bottom_sheet);
        if (bottomSheetView != null && !bottomSheetView.isLaidOut()) {
            // On cold start, wait for CoordinatorLayout to complete its initial layout pass
            bottomSheetView.post(this::expandBottomSheet);
        } else {
            expandBottomSheet();
        }
    }

    private void handleAssetLinkIntent(Intent intent) {
        AssetLinkUtil.AssetLink assetLink = AssetLinkUtil.parse(intent);
        if (assetLink == null) {
            return;
        }
        if (!isUserAuthenticated()) {
            pendingAssetLink = assetLink;
            intent.setData(null);
            return;
        }
        if (assetLinkNavigator != null) {
            assetLinkNavigator.open(assetLink);
        }
        intent.setData(null);
    }

    private boolean isUserAuthenticated() {
        return Preferences.getPassword() != null
                || (Preferences.getToken() != null && Preferences.getSalt() != null);
    }

    private void consumePendingAssetLink() {
        if (pendingAssetLink == null || assetLinkNavigator == null) {
            return;
        }
        assetLinkNavigator.open(pendingAssetLink);
        pendingAssetLink = null;
    }

    private void playDownloadedMedia(Intent intent) {
        String uriString = intent.getStringExtra(Constants.EXTRA_DOWNLOAD_URI);
        if (TextUtils.isEmpty(uriString)) {
            return;
        }

        Uri uri = Uri.parse(uriString);
        String mediaId = intent.getStringExtra(Constants.EXTRA_DOWNLOAD_MEDIA_ID);
        if (TextUtils.isEmpty(mediaId)) {
            mediaId = uri.toString();
        }

        String title = intent.getStringExtra(Constants.EXTRA_DOWNLOAD_TITLE);
        String artist = intent.getStringExtra(Constants.EXTRA_DOWNLOAD_ARTIST);
        String album = intent.getStringExtra(Constants.EXTRA_DOWNLOAD_ALBUM);
        int duration = intent.getIntExtra(Constants.EXTRA_DOWNLOAD_DURATION, 0);

        Bundle extras = new Bundle();
        extras.putString("id", mediaId);
        extras.putString("title", title);
        extras.putString("artist", artist);
        extras.putString("album", album);
        extras.putString("uri", uri.toString());
        extras.putString("type", Constants.MEDIA_TYPE_MUSIC);
        extras.putInt("duration", duration);

        MediaMetadata.Builder metadataBuilder = new MediaMetadata.Builder()
                .setExtras(extras)
                .setIsBrowsable(false)
                .setIsPlayable(true);

        if (!TextUtils.isEmpty(title)) metadataBuilder.setTitle(title);
        if (!TextUtils.isEmpty(artist)) metadataBuilder.setArtist(artist);
        if (!TextUtils.isEmpty(album)) metadataBuilder.setAlbumTitle(album);

        MediaItem mediaItem = new MediaItem.Builder()
                .setMediaId(mediaId)
                .setMediaMetadata(metadataBuilder.build())
                .setUri(uri)
                .setMimeType(MimeTypes.BASE_TYPE_AUDIO)
                .setRequestMetadata(new MediaItem.RequestMetadata.Builder()
                        .setMediaUri(uri)
                        .setExtras(extras)
                        .build())
                .build();

        MediaManager.playDownloadedMediaItem(getMediaBrowserListenableFuture(), mediaItem);
    }

    private void fixUpEdgeToEdge() {
        View rootView = findViewById(android.R.id.content);
        ViewCompat.setOnApplyWindowInsetsListener(rootView, (v, insets) -> {
            Insets systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars());
            Insets displayCutout = insets.getInsets(WindowInsetsCompat.Type.displayCutout());

            int topPadding = Math.max(systemBars.top, displayCutout.top);

            // The insets arrive after the first layout and change when the bars show or hide: the
            // peek of the hidden-bottom-bar layout depends on this value, so it is applied again.
            if (systemBars.bottom != systemBarsBottomInset) {
                systemBarsBottomInset = systemBars.bottom;
                if (bottomSheetController != null && Preferences.getHideBottomNavbarOnPortrait() && !isLandscape) {
                    bottomSheetController.setPeekHeight(56, getResources().getDisplayMetrics().density, systemBarsBottomInset);
                }
            }

            rootView.setPadding(
                    systemBars.left,
                    topPadding,
                    systemBars.right,
                    0
            );

            return new WindowInsetsCompat.Builder(insets)
                    .setInsets(WindowInsetsCompat.Type.systemBars(), Insets.of(systemBars.left, 0, systemBars.right, systemBars.bottom))
                    .setInsets(WindowInsetsCompat.Type.statusBars(), Insets.NONE)
                    .setInsets(WindowInsetsCompat.Type.displayCutout(), Insets.of(displayCutout.left, 0, displayCutout.right, displayCutout.bottom))
                    .build();
        });
    }

    private void setupLoginActivity(Bundle savedInstanceState) {
        String triggerArg = savedInstanceState == null ? getIntent().getStringExtra("LOGIN_ACTIVITY_INTENT") : null;
        if ("open_legacy_login_fragment".equals(triggerArg)) {
            goToLogin();
        } else if ("open_legacy_settings_fragment".equals(triggerArg)) {
            goToHome();
        }

        AppShortcuts.publish(this);
    }
}
