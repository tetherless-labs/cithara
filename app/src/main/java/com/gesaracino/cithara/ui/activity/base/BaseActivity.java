package com.gesaracino.cithara.ui.activity.base;

import android.content.ComponentName;
import android.os.Bundle;
import android.view.WindowManager;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.app.ActivityCompat;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.exoplayer.offline.DownloadService;
import androidx.media3.session.MediaBrowser;
import androidx.media3.session.SessionToken;

import com.gesaracino.cithara.helper.ThemeHelper;
import com.gesaracino.cithara.service.DownloaderService;
import com.gesaracino.cithara.service.MediaService;
import com.gesaracino.cithara.ui.server.LocalNetworkPermission;
import com.gesaracino.cithara.util.Flavors;
import com.gesaracino.cithara.util.Preferences;
import com.google.common.util.concurrent.ListenableFuture;

import java.util.List;

@UnstableApi
public class BaseActivity extends AppCompatActivity {
    private static final String TAG = "BaseActivity";

    private String themeSignature = "";
    private static final String STATE_LOCAL_NETWORK_REQUEST_OPEN = "local_network_request_open";
    private static final int LOCAL_NETWORK_REQUEST_CODE = 101;

    private boolean localNetworkRequestOpen = false;
    private boolean localNetworkRequestWasOpen = false;
    private boolean createdFromSavedState = false;

    private ListenableFuture<MediaBrowser> mediaBrowserListenableFuture;

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        ThemeHelper.enableThemeSwitch(this);
        themeSignature = generateThemeSignature();
        super.onCreate(savedInstanceState);
        Flavors.initializeCastContext(this);
        initializeDownloader();
        checkAlwaysOnDisplay();
        createdFromSavedState = savedInstanceState != null;
        localNetworkRequestWasOpen = savedInstanceState != null && savedInstanceState.getBoolean(STATE_LOCAL_NETWORK_REQUEST_OPEN);
    }

    @Override
    protected void onStart() {
        // Fragments start inside super.onStart(), and an observer that reaches the browser can run there, so the browser has to exist first.
        initializeBrowser();
        super.onStart();
        ThemeHelper.setNavigationBarColor(this);
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (!ThemeHelper.themeSignature().equals(themeSignature)) {
            ActivityCompat.recreate(this);
        }
    }

    @Override
    protected void onStop() {
        releaseBrowser();
        super.onStop();
    }

    @Override
    protected void onSaveInstanceState(@NonNull Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putBoolean(STATE_LOCAL_NETWORK_REQUEST_OPEN, localNetworkRequestOpen);
    }

    /**
     * Asks for "Nearby devices" when one of {@code addresses} is on the local network and the
     * permission is missing (Android 17 and later), and does nothing otherwise. It is meant for
     * {@code onCreate}: a new activity asks, and a recreated one asks again only when the request was
     * still open, because Android refuses a second request while one is open and answers the repeat
     * with empty arrays, which keeps the first one's answer coming. A recreated activity whose
     * request was already answered does not ask again, so a rotation never repeats the prompt.
     */
    protected void requestLocalNetworkPermissionIfNeeded(@NonNull List<String> addresses) {
        if (createdFromSavedState && !localNetworkRequestWasOpen) return;
        if (!LocalNetworkPermission.needsRequest(this, addresses)) return;

        ActivityCompat.requestPermissions(this, new String[]{LocalNetworkPermission.PERMISSION}, LOCAL_NETWORK_REQUEST_CODE);
        // Set after the call, since a recreate's repeat request is refused inside it with empty arrays while the first is still open.
        localNetworkRequestOpen = true;
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, @NonNull String[] permissions, @NonNull int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == LOCAL_NETWORK_REQUEST_CODE) localNetworkRequestOpen = false;
    }

    protected boolean isLocalNetworkRequestOpen() {
        return localNetworkRequestOpen;
    }

    private void checkAlwaysOnDisplay() {
        if (Preferences.isDisplayAlwaysOn()) {
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        }
    }

    private void initializeBrowser() {
        mediaBrowserListenableFuture = new MediaBrowser.Builder(this, new SessionToken(this, new ComponentName(this, MediaService.class))).buildAsync();
    }

    private void releaseBrowser() {
        MediaBrowser.releaseFuture(mediaBrowserListenableFuture);
    }

    public ListenableFuture<MediaBrowser> getMediaBrowserListenableFuture() {
        return mediaBrowserListenableFuture;
    }

    private void initializeDownloader() {
        try {
            DownloadService.start(this, DownloaderService.class);
        } catch (IllegalStateException e) {
            DownloadService.startForeground(this, DownloaderService.class);
        }
    }

    private String generateThemeSignature() {
        String accent = (Preferences.isDynamicColorAccent())
                ? "DYNAMIC"
                : Preferences.getColorAccent();
        String theme = Preferences.getTheme();
        String black = String.valueOf(Preferences.isDarkThemeBlack());
        return theme + "|" + black + "|" + accent;
    }
}
