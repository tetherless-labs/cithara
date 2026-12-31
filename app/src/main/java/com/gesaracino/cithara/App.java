package com.gesaracino.cithara;

import android.app.Application;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.Resources;
import android.os.StrictMode;

import androidx.annotation.NonNull;
import androidx.annotation.OptIn;
import androidx.media3.common.util.UnstableApi;
import androidx.preference.PreferenceManager;

import com.gesaracino.cithara.diagnostics.ServerLog;
import com.gesaracino.cithara.helper.ThemeHelper;
import com.gesaracino.cithara.library.LibraryRuntime;
import com.gesaracino.cithara.model.Server;
import com.gesaracino.cithara.subsonic.Subsonic;
import com.gesaracino.cithara.subsonic.SubsonicPreferences;
import com.gesaracino.cithara.ui.crash.CrashActivity;
import com.gesaracino.cithara.util.AppAccess;
import com.gesaracino.cithara.util.ClientCertManager;
import com.gesaracino.cithara.util.DownloadStorageMigration;
import com.gesaracino.cithara.util.ImageSizeMigration;
import com.gesaracino.cithara.util.IncompleteSignInRepair;
import com.gesaracino.cithara.util.LocalizedResources;
import com.gesaracino.cithara.util.Preferences;
import com.gesaracino.cithara.util.StoredValueRepair;

import cat.ereza.customactivityoncrash.config.CaocConfig;
import kotlin.Unit;

public class App extends Application {
    private static App instance;
    private static Context context;
    private static Subsonic subsonic;
    private static SharedPreferences preferences;

    // On Android 7-12 the language chosen in Settings reaches activities only. Everything that reads
    // strings through the application context (notifications, workers, toasts, widget) or through
    // App.getContext() would use the system language, so the application itself carries it. A
    // no-op on 13+ and for "System language".
    private final LocalizedResources localizedResources = new LocalizedResources();

    @Override
    protected void attachBaseContext(Context base) {
        super.attachBaseContext(localizedResources.attach(base));
    }

    @Override
    public Resources getResources() {
        return localizedResources.resourcesOr(super::getResources);
    }

    @OptIn(markerClass = UnstableApi.class)
    @Override
    public void onCreate() {
        super.onCreate();

        // Follows a language chosen while the app runs (the resources above switch with it).
        localizedResources.start(PreferenceManager.getDefaultSharedPreferences(this), changed -> Unit.INSTANCE);

        if (BuildConfig.DEBUG) {
            // Log-only (D-8). A violation whose stack contains com.gesaracino.cithara.library or
            // com.gesaracino.cithara.database.library is a defect; older ones are recorded, not fixed.
            StrictMode.setThreadPolicy(new StrictMode.ThreadPolicy.Builder()
                    .detectDiskReads()
                    .detectDiskWrites()
                    .detectNetwork()
                    .penaltyLog()
                    .build());
        }

        // Capture crash logs
        CaocConfig.Builder.create()
                .backgroundMode(CaocConfig.BACKGROUND_MODE_SHOW_CUSTOM) //default: CaocConfig.BACKGROUND_MODE_SHOW_CUSTOM
                .enabled(true) //default: true
                .showErrorDetails(true) //default: true
                .showRestartButton(true) //default: true
                .logErrorOnRestart(true) //default: true
                .trackActivities(false) //default: false
                .minTimeBetweenCrashesMs(3000) //default: 3000
                .errorDrawable(R.drawable.ui_crash) //default: bug image
                .restartActivity(null) //default: null (your app's launch activity)
                .errorActivity(CrashActivity.class) //default: null (default error activity)
                .eventListener(null) //default: null
                .customCrashDataCollector(null) //default: null
                .apply();

        // Tells at once whether an activity is started (the restart after a restore needs it).
        registerActivityLifecycleCallbacks(com.gesaracino.cithara.util.ActivityTracker.Companion.getShared().getCallbacks());

        SharedPreferences sharedPreferences = PreferenceManager.getDefaultSharedPreferences(getApplicationContext());
        String themePref = sharedPreferences.getString(Preferences.THEME, ThemeHelper.DEFAULT_MODE);
        ThemeHelper.applyTheme(themePref);

        instance = new App();
        context = getApplicationContext();
        preferences = PreferenceManager.getDefaultSharedPreferences(context);

        // Before anything reads an address: drops the keys of the retired local-address feature.
        Preferences.removeRetiredAddressKeys(preferences);

        // Before anything reads a cover size, and before the Settings screen can store its defaults.
        ImageSizeMigration.runIfNeeded(preferences);

        // Before a Settings row reads a stored value its list no longer offers (see StoredValueRepair).
        StoredValueRepair.runIfNeeded(preferences);

        // Before anything builds a client: forgets a password or token without its user name or server address.
        IncompleteSignInRepair.runIfNeeded(preferences);

        // Before anything can open the download manager, which opens the folder this decides.
        DownloadStorageMigration.runIfNeeded(context);

        ClientCertManager.setupSslSocketFactory(context);

        LibraryRuntime.start(this);

        // Trims a server log that is on, off the main thread.
        ServerLog.onAppStart();

        // Google Play edition only: refreshes the cached purchase (async, never blocks start-up).
        AppAccess.refresh(context);
    }

    public static App getInstance() {
        if (instance == null) {
            instance = new App();
        }

        return instance;
    }

    public static Context getContext() {
        if (context == null) {
            context = getInstance();
        }

        return context;
    }

    public static Subsonic getSubsonicClientInstance(boolean override) {
        if (subsonic == null || override) {
            subsonic = getSubsonicClient();
        }
        return subsonic;
    }

    // Pinned to the given address, with the signed-in server's credentials.
    public static Subsonic getSubsonicClientInstance(String serverAddress) {
        return buildSubsonicClient(
                serverAddress,
                Preferences.getUser(),
                Preferences.getPassword(),
                Preferences.getToken(),
                Preferences.getSalt(),
                Preferences.isLowScurity()
        );
    }

    // For a server the app is not signed in to, so it can be reached before anything about it is
    // written to the preferences.
    public static Subsonic getSubsonicClientInstance(Server server) {
        return buildSubsonicClient(
                server.getAddress(),
                server.getUsername(),
                server.getPassword(),
                null,
                null,
                server.isLowSecurity()
        );
    }

    private static Subsonic buildSubsonicClient(String serverAddress, String username,
                                                String password, String token, String salt,
                                                boolean isLowSecurity) {
        SubsonicPreferences preferences = new SubsonicPreferences();
        preferences.setServerUrl(serverAddress);
        preferences.setUsername(username);
        preferences.setAuthentication(password, token, salt, isLowSecurity);

        return new Subsonic(preferences);
    }

    public SharedPreferences getPreferences() {
        if (preferences == null) {
            preferences = PreferenceManager.getDefaultSharedPreferences(context);
        }

        return preferences;
    }

    public static void refreshSubsonicClient() {
        subsonic = getSubsonicClient();
    }

    private static Subsonic getSubsonicClient() {
        SubsonicPreferences preferences = getSubsonicPreferences();

        if (preferences.getAuthentication() != null) {
            if (preferences.getAuthentication().getPassword() != null)
                Preferences.setPassword(preferences.getAuthentication().getPassword());
            if (preferences.getAuthentication().getToken() != null)
                Preferences.setToken(preferences.getAuthentication().getToken());
            if (preferences.getAuthentication().getSalt() != null)
                Preferences.setSalt(preferences.getAuthentication().getSalt());
        }

        return new Subsonic(preferences);
    }

    @NonNull
    private static SubsonicPreferences getSubsonicPreferences() {
        String server = Preferences.getServer();
        String username = Preferences.getUser();
        String password = Preferences.getPassword();
        String token = Preferences.getToken();
        String salt = Preferences.getSalt();
        boolean isLowSecurity = Preferences.isLowScurity();

        SubsonicPreferences preferences = new SubsonicPreferences();
        preferences.setServerUrl(server);
        preferences.setUsername(username);
        preferences.setAuthentication(password, token, salt, isLowSecurity);

        return preferences;
    }
}
