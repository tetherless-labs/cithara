package com.gesaracino.cithara.ui.fragment;

import android.animation.ValueAnimator;
import android.app.Activity;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.res.Resources;
import android.graphics.drawable.ColorDrawable;
import android.media.audiofx.AudioEffect;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.text.InputFilter;
import android.text.InputType;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.OptIn;
import androidx.annotation.StringRes;
import androidx.appcompat.app.AppCompatDelegate;
import androidx.core.os.LocaleListCompat;
import androidx.documentfile.provider.DocumentFile;
import androidx.lifecycle.Observer;
import androidx.lifecycle.ViewModelProvider;
import androidx.media3.common.util.UnstableApi;
import androidx.navigation.NavController;
import androidx.navigation.NavOptions;
import androidx.navigation.fragment.NavHostFragment;
import androidx.preference.EditTextPreference;
import androidx.preference.ListPreference;
import androidx.preference.Preference;
import androidx.preference.PreferenceCategory;
import androidx.preference.PreferenceFragmentCompat;
import androidx.preference.PreferenceManager;
import androidx.preference.PreferenceGroup;
import androidx.preference.PreferenceScreen;
import androidx.preference.SeekBarPreference;
import androidx.preference.SwitchPreference;
import androidx.recyclerview.widget.RecyclerView;

import com.gesaracino.cithara.BuildConfig;
import com.gesaracino.cithara.R;
import com.gesaracino.cithara.core.network.NetworkGraph;
import com.gesaracino.cithara.interfaces.DialogClickCallback;
import com.gesaracino.cithara.interfaces.ScanCallback;
import com.gesaracino.cithara.equalizer.ParametricProfile;
import com.gesaracino.cithara.model.Server;
import com.gesaracino.cithara.repository.ActionResult;
import com.gesaracino.cithara.repository.ServerRepository;
import com.gesaracino.cithara.service.MediaService;
import com.gesaracino.cithara.service.QueuePreloader;
import com.gesaracino.cithara.library.outbox.UnsentChanges;
import com.gesaracino.cithara.library.outbox.UnsentChangesList;
import com.gesaracino.cithara.ui.activity.MainActivity;
import com.gesaracino.cithara.ui.offline.SignOutConfirmation;
import com.gesaracino.cithara.ui.server.OfflineEntry;
import com.gesaracino.cithara.ui.dialog.DeleteDownloadStorageDialog;
import com.gesaracino.cithara.ui.dialog.DownloadStorageDialog;
import com.gesaracino.cithara.ui.dialog.StarredAlbumSyncDialog;
import com.gesaracino.cithara.ui.dialog.StarredArtistSyncDialog;
import com.gesaracino.cithara.ui.dialog.StarredSyncDialog;
import com.gesaracino.cithara.ui.dialog.StreamingCacheStorageDialog;
import com.gesaracino.cithara.ui.feedback.ActionFeedback;
import com.gesaracino.cithara.ui.feedback.LegacyActionMessages;
import com.gesaracino.cithara.ui.login.LoginActivity;
import com.gesaracino.cithara.ui.settings.AccountCardPreference;
import com.gesaracino.cithara.ui.settings.BackgroundPlayback;
import com.gesaracino.cithara.ui.settings.SafeListSummary;
import com.gesaracino.cithara.ui.settings.SystemEqualizerRow;
import com.gesaracino.cithara.ui.settings.SystemEqualizerRowState;
import com.gesaracino.cithara.ui.settings.ServerLogSettings;
import com.gesaracino.cithara.ui.settings.SettingsCardDecoration;
import com.gesaracino.cithara.ui.settings.SettingsFlavorRules;
import com.gesaracino.cithara.ui.settings.SettingsPageTitle;
import com.gesaracino.cithara.ui.settings.SettingsVisibility;
import com.gesaracino.cithara.ui.settings.SettingsVisibilityState;
import com.gesaracino.cithara.ui.purchase.PlayPurchaseDelegate;
import com.gesaracino.cithara.ui.settings.StreamingCacheStorageRow;
import com.gesaracino.cithara.ui.settings.TranscodeFormatLists;
import com.gesaracino.cithara.subsonic.media.TranscodeFormats;
import com.gesaracino.cithara.util.DownloadGate;
import com.gesaracino.cithara.util.DownloadStorage;
import com.gesaracino.cithara.util.DownloadUtil;
import com.gesaracino.cithara.subsonic.models.MusicFolder;
import com.gesaracino.cithara.util.ExternalAudioReader;
import com.gesaracino.cithara.util.MusicFolderChoice;
import com.gesaracino.cithara.helper.ThemeChoice;
import com.gesaracino.cithara.util.Preferences;
import com.gesaracino.cithara.util.StreamingCacheStorage;
import com.gesaracino.cithara.util.UIUtil;
import com.google.android.material.color.MaterialColors;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.gesaracino.cithara.repository.DownloadRepository;
import com.gesaracino.cithara.viewmodel.MainViewModel;
import com.gesaracino.cithara.viewmodel.SettingViewModel;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * One page of the Settings screen. Without a root key it is the main list (account, search and the
 * rows that open the pages); with {@link PreferenceFragmentCompat#ARG_PREFERENCE_ROOT} set to a
 * {@code page_*} key it shows that page. {@link SettingsFragment} puts the pages on a back stack.
 */
@OptIn(markerClass = UnstableApi.class)
public class SettingsContainerFragment extends PreferenceFragmentCompat {

    private static final String TAG = "SettingsFragment";

    /** The title of the page, for the toolbar. */
    static final String ARG_TITLE = "settings_page_title";

    /** A setting to scroll to and flash when the page opens, from a search result. */
    static final String ARG_SCROLL_TO = "settings_scroll_to";

    private static final String KEY_SEARCH_BAR = "settings_search_bar";
    private static final String KEY_ACCOUNT_CARD = "settings_account_card";
    private MainActivity activity;
    private String signedInServerName;

    private SettingViewModel settingViewModel;
    private MainViewModel mainViewModel;

    private ActivityResultLauncher<Intent> directoryPickerLauncher;

    // Set while a change of download storage deletes the old downloads; a second one waits for it.
    private boolean downloadStorageChanging = false;

    private MediaService.LocalBinder mediaServiceBinder;
    private boolean isServiceBound = false;
    private boolean pendingEqualizerReload = false;
    private ActivityResultLauncher<Intent> equalizerResultLauncher;
    private ActivityResultLauncher<String[]> parametricEqPickerLauncher;

    private static final int PARAMETRIC_EQ_MAX_BYTES = 16 * 1024;
    private static final String STATE_PENDING_EQUALIZER_RELOAD = "pending_equalizer_reload";

    private static final long SCAN_STATUS_POLL_INTERVAL_MS = 2000;
    private final Handler scanStatusHandler = new Handler(Looper.getMainLooper());

    private boolean musicFoldersObserved = false;
    private PlayPurchaseDelegate playPurchaseDelegate;

    // Null until the server answers with its folder list.
    private Integer musicFolderCount = null;

    @Override
    public void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        equalizerResultLauncher = registerForActivityResult(
                new ActivityResultContracts.StartActivityForResult(),
                result -> {}
        );

        parametricEqPickerLauncher = registerForActivityResult(
                new ActivityResultContracts.OpenDocument(),
                uri -> {
                    if (uri != null) importParametricEq(uri);
                });

        directoryPickerLauncher = registerForActivityResult(
                new ActivityResultContracts.StartActivityForResult(),
                result -> {
                    if (result.getResultCode() == Activity.RESULT_OK) {
                        Intent data = result.getData();
                        if (data != null) {
                            Uri uri = data.getData();
                            if (uri != null) {
                                requireContext().getContentResolver().takePersistableUriPermission(
                                        uri,
                                        Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                                );

                                // Always taken, so picking the folder in use again renews its access.
                                requestDownloadStorageChange(uri.toString());
                            }
                        }
                    }
                });

        // Registered on this fragment's own manager, which is also the one the dialog is shown on,
        // so a page of the settings that is not on screen never gets the answer.
        getChildFragmentManager().setFragmentResultListener(
                DownloadStorageDialog.REQUEST_KEY,
                this,
                (requestKey, result) -> onDownloadStorageChosen(result.getInt(DownloadStorageDialog.RESULT_CHOICE))
        );

        // Cancel, Back or a tap outside on a "Sync starred ..." warning: the switch goes back off.
        // A result, not a callback in the dialog, so it also works after a rotation.
        listenForSyncCancel(StarredSyncDialog.REQUEST_KEY, "sync_starred_tracks_for_offline_use");
        listenForSyncCancel(StarredAlbumSyncDialog.REQUEST_KEY, "sync_starred_albums_for_offline_use");
        listenForSyncCancel(StarredArtistSyncDialog.REQUEST_KEY, "sync_starred_artists_for_offline_use");
    }

    private void listenForSyncCancel(String requestKey, String preferenceKey) {
        getChildFragmentManager().setFragmentResultListener(requestKey, this, (key, result) -> {
            Preference sync = findPreference(preferenceKey);
            if (sync instanceof SwitchPreference) ((SwitchPreference) sync).setChecked(false);
        });
    }

    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, ViewGroup container, Bundle savedInstanceState) {
        activity = (MainActivity) getActivity();

        View view = super.onCreateView(inflater, container, savedInstanceState);
        settingViewModel = new ViewModelProvider(requireActivity()).get(SettingViewModel.class);
        mainViewModel = new ViewModelProvider(requireActivity()).get(MainViewModel.class);

        if (view != null) {
            getListView().setPadding(0, 0, 0, (int) getResources().getDimension(R.dimen.global_padding_bottom));
            // The rows are drawn as cards, which replace the divider lines.
            setDivider(null);
            getListView().addItemDecoration(SettingsCardDecoration.forPreferences(requireContext(), this::getPreferenceScreen));
        }

        return view;
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        if (isMainList()) {
            setupMainList();
        } else if (getParentFragment() instanceof SettingsFragment) {
            // After a language change the activity is recreated and the toolbar may have taken the
            // title saved in the arguments; the page's own title is in the current language.
            ((SettingsFragment) getParentFragment()).updateToolbarTitle();
        }
    }

    /** The title of this page in the current language, or the one it was opened with. */
    @Nullable
    CharSequence pageTitle() {
        PreferenceScreen screen = getPreferenceScreen();
        return SettingsPageTitle.INSTANCE.resolve(
                screen == null ? null : screen.getTitle(),
                getArguments() == null ? null : getArguments().getCharSequence(ARG_TITLE));
    }

    /** True for the main list, false for a page. */
    boolean isMainList() {
        Bundle arguments = getArguments();
        return arguments == null || arguments.getString(ARG_PREFERENCE_ROOT) == null;
    }

    /** A row of the main list that holds a page opens it on top, which {@link SettingsFragment} does. */
    @Override
    public void onNavigateToScreen(@NonNull PreferenceScreen preferenceScreen) {
        if (getParentFragment() instanceof SettingsFragment) {
            ((SettingsFragment) getParentFragment())
                    .openPage(preferenceScreen.getKey(), preferenceScreen.getTitle(), null);
        } else {
            super.onNavigateToScreen(preferenceScreen);
        }
    }

    @Override
    public void onStart() {
        super.onStart();
        activity.setBottomNavigationBarVisibility(false);
        activity.setBottomSheetVisibility(false);
    }

    @Override
    public void onResume() {
        super.onResume();

        // The main list only has the search bar, the account and the rows that open the pages. The
        // settings themselves, and everything attached to them, live on the pages.
        if (isMainList()) return;

        setTranscodeFormats();
        setStreamingCacheSize();
        setAppLanguage();
        setMusicLibrary();
        setVersion();
        if (playPurchaseDelegate != null) playPurchaseDelegate.refresh();
        setNetorkPingTimeoutBase();

        actionPermission();
        actionBackup();
        actionTheme();
        actionScan();
        actionSyncStarredAlbums();
        actionSyncStarredTracks();
        actionSyncStarredArtists();
        actionChangeStreamingCacheStorage();
        actionChangeDownloadStorage();
        actionSetSongPreloadBuffer();
        actionSetCacheSummaries();
        actionSetPreampSummary();
        actionDeleteDownloadStorage();
        actionBackgroundPlayback();
        actionKeepScreenOn();
        actionAutoDownloadLyrics();
        actionLanRemote();
        actionLanPlayback();
        ServerLogSettings.bind(this, this::applyVisibilityRules);

        if (findPreference("selected_equalizer") != null) {
            bindMediaService();
        }
        actionBuiltinEqualizer();
        actionEqualizerSelector();
        actionParametricEqImport();

        applyVisibilityRules();
        scrollToRequestedSetting();
    }

    @Override
    public void onDestroyView() {
        if (playPurchaseDelegate != null) {
            playPurchaseDelegate.close();
            playPurchaseDelegate = null;
        }
        super.onDestroyView();

        scanStatusHandler.removeCallbacksAndMessages(null);

        // The flag means "this view already has the observer", and a child fragment can outlive
        // its parent's view, so it has to be cleared with the view rather than the instance.
        musicFoldersObserved = false;
    }

    /**
     * Rows without an icon start at the card's edge instead of leaving an empty icon column. The
     * pages of the main list keep theirs; their own items are handled when the page opens.
     */
    private static void dropEmptyIconSpace(PreferenceGroup group) {
        for (int i = 0; i < group.getPreferenceCount(); i++) {
            Preference pref = group.getPreference(i);
            if (pref.getIcon() == null) pref.setIconSpaceReserved(false);
            if (pref instanceof PreferenceGroup && !(pref instanceof PreferenceScreen)) {
                dropEmptyIconSpace((PreferenceGroup) pref);
            }
        }
    }

    @Override
    public void onCreatePreferences(Bundle savedInstanceState, String rootKey) {
        setPreferencesFromResource(R.xml.global_preferences, rootKey);

        // On every page, and on the main list the search reads, so a setting the flavor does not
        // have can be neither opened nor found.
        SettingsFlavorRules.apply(getPreferenceScreen(), BuildConfig.FLAVOR);
        dropEmptyIconSpace(getPreferenceScreen());
        setTranscodeFormats();
        // Before the lists read their value: a stored value a list does not offer shows "Not set".
        SafeListSummary.applyTo(getPreferenceScreen());

        // Only the About page: the main list holds the whole tree but must not open a billing connection.
        if (SettingsFlavorRules.connectsToBilling(rootKey, findPreference(SettingsFlavorRules.PLAY_PURCHASE_SECTION) != null)) {
            playPurchaseDelegate = PlayPurchaseDelegate.Companion.create();
            if (playPurchaseDelegate != null) playPurchaseDelegate.bind(this);
        }

        if (rootKey == null && getParentFragment() instanceof SettingsFragment) {
            ((SettingsFragment) getParentFragment()).setMainListScreen(getPreferenceScreen());
        }

        SwitchPreference downloadWifiOnlyPreference = findPreference("download_wifi_only");
        if (downloadWifiOnlyPreference != null) {
            downloadWifiOnlyPreference.setOnPreferenceChangeListener((preference, newValue) -> {
                if (newValue instanceof Boolean) {
                    boolean enabled = (Boolean) newValue;
                    Preferences.setDownloadWifiOnly(enabled);
                    // The downloads hold back or go on at once (the app's storage: the manager is paused or resumed;
                    // the folder works: the worker checks), see DownloadGate.
                    DownloadGate.refresh(requireContext());
                }
                return true;
            });
        }
    }

    /** Wires the rows of the main list: the search bar and the account card with its Sign out button. */
    private void setupMainList() {
        Preference searchBar = findPreference(KEY_SEARCH_BAR);
        if (searchBar != null) {
            searchBar.setOnPreferenceClickListener(preference -> {
                if (getParentFragment() instanceof SettingsFragment) {
                    ((SettingsFragment) getParentFragment()).enterSearch();
                }
                return true;
            });
        }

        AccountCardPreference card = findPreference(KEY_ACCOUNT_CARD);

        // Signing out goes back to the server list, where another server can be picked, as the
        // "Log out" row did.
        if (card != null) {
            // Unless the server answers properly, or with changes not sent yet, it asks first; online with nothing unsent it signs out at once.
            card.setOnSignOutListener(() -> UnsentChanges.shared.countAsync(Preferences.getServerId(), unsent -> {
                if (!isAdded() || getActivity() == null) return;
                String password = Preferences.getPassword();
                boolean hasSecret = password != null && !password.isEmpty();
                // Offline, a server with a stored password and a saved library can be opened again from the server list.
                OfflineEntry.shared.reopenableAsync(Preferences.getServerId(), hasSecret, reopenable -> {
                    if (!isAdded() || getActivity() == null) return;
                    SignOutConfirmation.show(
                            activity,
                            signedInServerName,
                            NetworkGraph.getOfflineMode().currentStatus(),
                            unsent,
                            reopenable,
                            activity::quit);
                });
            }));
            card.setAccount(Preferences.getUser(), null, Preferences.getServer());
            // "Changes waiting to sync (N)": only while something waits; it opens the list.
            card.setOnWaitingChangesListener(() -> {
                if (isAdded() && getActivity() != null) activity.openPendingChanges();
            });
            UnsentChangesList.activeServerCountLiveData().observe(getViewLifecycleOwner(), count ->
                    card.setWaitingChanges(count == null ? 0 : count));
        }

        // The name of a server is in the server table, not in the preferences.
        new ServerRepository().getLiveServer().observe(getViewLifecycleOwner(), servers -> {
            String serverId = Preferences.getServerId();
            Server active = null;
            if (servers != null && serverId != null) {
                for (Server server : servers) {
                    if (serverId.equals(server.getServerId())) active = server;
                }
            }
            String name = active != null ? active.getServerName() : null;
            signedInServerName = name;
            String address = active != null ? active.getAddress() : Preferences.getServer();
            if (card != null) card.setAccount(Preferences.getUser(), name, address);
        });

        NetworkGraph.getOfflineMode().isOfflineLiveData().observe(getViewLifecycleOwner(), offline -> {
            if (card != null) card.setOffline(Boolean.TRUE.equals(offline));
        });
    }

    /** Brings the setting a search result pointed at into view and flashes it. Once per request. */
    private void scrollToRequestedSetting() {
        Bundle arguments = getArguments();
        String key = arguments == null ? null : arguments.getString(ARG_SCROLL_TO);
        if (key == null) return;
        arguments.remove(ARG_SCROLL_TO);

        Preference target = findPreference(key);
        if (target == null || !target.isVisible()) return;
        scrollToPreference(target);

        RecyclerView list = getListView();
        // The row exists once the list has laid out at the new position.
        list.postDelayed(() -> flash(key), 300);
    }

    private void flash(String key) {
        if (getView() == null) return;
        RecyclerView list = getListView();
        if (!(list.getAdapter() instanceof PreferenceGroup.PreferencePositionCallback)) return;
        int position = ((PreferenceGroup.PreferencePositionCallback) list.getAdapter()).getPreferenceAdapterPosition(key);
        RecyclerView.ViewHolder holder = position < 0 ? null : list.findViewHolderForAdapterPosition(position);
        if (holder == null) return;

        View row = holder.itemView;
        ColorDrawable highlight = new ColorDrawable(
                MaterialColors.getColor(row, androidx.appcompat.R.attr.colorPrimary));
        highlight.setAlpha(0);
        highlight.setBounds(0, 0, row.getWidth(), row.getHeight());
        row.getOverlay().add(highlight);
        ValueAnimator animator = ValueAnimator.ofInt(0, 70, 0, 70, 0);
        animator.setDuration(1400);
        animator.addUpdateListener(animation -> highlight.setAlpha((Integer) animation.getAnimatedValue()));
        animator.addListener(new android.animation.AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(android.animation.Animator animation) {
                row.getOverlay().remove(highlight);
            }
        });
        animator.start();
    }

    /**
     * Applies what depends on the current state: the rows that show only in some cases (the
     * equalizer ones, the storage ones, the library when there is a choice, the LAN player).
     *
     * Everything is made visible first, and then each check hides what it has to, so a check that
     * no longer applies does not leave its row hidden.
     */
    private void applyVisibilityRules() {
        PreferenceScreen screen = getPreferenceScreen();
        if (screen == null) return;

        resetVisibility(screen);

        // One state for every rule below; the search reads the same rules (SettingsVisibility).
        SettingsVisibilityState state = visibilityState();
        checkSystemEqualizer(state);
        checkCacheStorage();
        checkStorage();
        checkMusicLibrary(state);
        checkLanPlayback(state);
        ServerLogSettings.applyVisibility(this, state);
        hideEmptySections(screen);

        if (getListView() != null && getListView().getAdapter() != null) {
            getListView().getAdapter().notifyDataSetChanged();
        }
    }

    /** A section whose rows are all hidden would show its title over nothing. */
    private boolean hideEmptySections(PreferenceGroup group) {
        boolean anyVisible = false;
        for (int i = 0; i < group.getPreferenceCount(); i++) {
            Preference pref = group.getPreference(i);
            if (pref instanceof PreferenceCategory) {
                boolean hasVisibleRow = hideEmptySections((PreferenceGroup) pref);
                pref.setVisible(hasVisibleRow);
                anyVisible |= hasVisibleRow;
            } else {
                if (pref instanceof PreferenceGroup) hideEmptySections((PreferenceGroup) pref);
                anyVisible |= pref.isVisible();
            }
        }
        return anyVisible;
    }

    private void resetVisibility(PreferenceGroup group) {
        for (int i = 0; i < group.getPreferenceCount(); i++) {
            Preference pref = group.getPreference(i);
            pref.setVisible(true);
            if (pref instanceof PreferenceGroup) {
                resetVisibility((PreferenceGroup) pref);
            }
        }
    }

    private SettingsVisibilityState visibilityState() {
        return new SettingsVisibilityState(
                Preferences.getSelectedEqualizer(),
                Preferences.isServerLogEnabled(),
                Preferences.isLanRemoteEnabled(),
                musicFolderCount,
                Preferences.getActiveMusicFolderId() != null);
    }

    private void checkSystemEqualizer(SettingsVisibilityState visibility) {
        Preference equalizer = findPreference("system_equalizer");
        Preference builtinEqualizer = findPreference("builtin_equalizer");

        int selectedEqValue = visibility.getSelectedEqualizer();

        if (builtinEqualizer != null) {
            builtinEqualizer.setVisible(SettingsVisibility.isVisible(SettingsVisibility.BUILTIN_EQUALIZER, visibility));
        }

        Preference parametricEqImport = findPreference("parametric_eq_import");
        if (parametricEqImport != null) {
            parametricEqImport.setVisible(SettingsVisibility.isVisible(SettingsVisibility.PARAMETRIC_EQ_IMPORT, visibility));
        }

        if (equalizer != null) {
            Intent intent = new Intent(AudioEffect.ACTION_DISPLAY_AUDIO_EFFECT_CONTROL_PANEL)
                    .putExtra(AudioEffect.EXTRA_PACKAGE_NAME, requireContext().getPackageName());

            // Seeing the handler needs the <queries> entry in the manifest (package visibility).
            boolean hasHandler = intent.resolveActivity(requireActivity().getPackageManager()) != null;
            SystemEqualizerRowState state = SystemEqualizerRow.stateFor(selectedEqValue, hasHandler);

            equalizer.setVisible(state != SystemEqualizerRowState.Hidden);
            equalizer.setEnabled(state == SystemEqualizerRowState.Enabled);
            equalizer.setSummary(state == SystemEqualizerRowState.DisabledNoHandler
                    ? R.string.settings_system_equalizer_none
                    : R.string.settings_system_equalizer_summary);
            equalizer.setOnPreferenceClickListener(state == SystemEqualizerRowState.Enabled
                    ? preference -> {
                        equalizerResultLauncher.launch(intent);
                        return true;
                    }
                    : null);
        }
    }

    private void checkCacheStorage() {
        Preference storage = findPreference(StreamingCacheStorageRow.KEY);

        if (storage == null) return;

        // Never hidden: without a card the row says Internal and that a microSD card would let you
        // move the cache.
        StreamingCacheStorageRow.refresh(storage, Preferences.getStreamingCacheStoragePreference(),
                StreamingCacheStorage.hasCard(requireContext()));
    }

    private void checkStorage() {
        Preference storage = findPreference("download_storage");

        if (storage == null) return;

        String directoryUri = Preferences.getDownloadDirectoryUri();
        if (DownloadStorage.isDirectory(directoryUri)) {
            storage.setSummary(getString(R.string.settings_download_storage_directory_summary,
                    DownloadStorage.folderLabel(directoryUri)));
        } else {
            storage.setSummary(R.string.download_storage_internal_dialog_negative_button);
        }
    }

    private void setNetorkPingTimeoutBase() {
        EditTextPreference networkPingTimeoutBase = findPreference("network_ping_timeout_base");

        if (networkPingTimeoutBase != null) {
            // The number alone said nothing: show the unit and what the value is used for. The value the app
            // uses is read, so a stored value that is out of range shows what actually applies.
            networkPingTimeoutBase.setSummaryProvider((Preference.SummaryProvider<EditTextPreference>) preference ->
                    getString(R.string.settings_server_wait_summary_value, Preferences.getNetworkPingTimeout()));
            networkPingTimeoutBase.setOnBindEditTextListener(editText -> {
                editText.setInputType(InputType.TYPE_CLASS_NUMBER);
                editText.setFilters(new InputFilter[]{ (source, start, end, dest, dstart, dend) -> {
                    for (int i = start; i < end; i++) {
                        if (!Character.isDigit(source.charAt(i))) {
                            return "";
                        }
                    }
                    return null;
                }});
            });

            networkPingTimeoutBase.setOnPreferenceChangeListener((preference, newValue) -> {
                // Whole seconds from 1 to 60: a huge value once made the probe timeout negative and crashed the start.
                boolean valid = Preferences.parsePingTimeout((String) newValue) != null;
                if (!valid) ActionFeedback.show(getActivity(), R.string.settings_network_ping_timeout_invalid);
                return valid;
            });
        }
    }

    /**
     * The three format lists (Wi-Fi, mobile data, downloads) offer only what the active server produces
     * (MEDIA-006). The stored values are not touched. Runs again on every return to the page: the
     * server, or what is known about it, may have changed meanwhile.
     */
    private void setTranscodeFormats() {
        TranscodeFormatLists.apply(getPreferenceScreen(), TranscodeFormats.offeredForActiveServer());
    }

    // Bytes the streaming cache's folder takes; -1 until it is read (off the main thread).
    private long streamingCacheUsedBytes = -1;

    private void setStreamingCacheSize() {
        ListPreference streamingCachePreference = findPreference("streaming_cache_size");

        if (streamingCachePreference != null) {
            Preference.SummaryProvider<ListPreference> provider = preference -> {
                CharSequence entry = preference.getEntry();

                if (entry == null) return null;

                // The size is read from the cache folder, never from the cache itself: opening this page must not
                // build the cache (with the size stored at that moment). Until the folder is read it shows a dash.
                String used = streamingCacheUsedBytes < 0
                        ? "–" : com.gesaracino.cithara.util.StreamingCacheUsageText.INSTANCE.figure(streamingCacheUsedBytes);
                return getString(R.string.settings_streaming_cache_size_summary, entry, used);
            };
            streamingCachePreference.setSummaryProvider(provider);

            Context appContext = requireContext().getApplicationContext();
            new Thread(() -> {
                long bytes = DownloadUtil.getStreamingCacheDiskUsage(appContext);
                new Handler(Looper.getMainLooper()).post(() -> {
                    if (!isAdded()) return;
                    streamingCacheUsedBytes = bytes;
                    streamingCachePreference.setSummaryProvider(provider); // sets it again to redraw the row
                });
            }, "streaming-cache-usage").start();

            // Choosing Disabled stops songs that played before from playing offline out of this cache, so it asks
            // first; Cancel keeps the old size. The size itself applies at the next start of the app (the cache is
            // built once per process), which the row's summary says.
            streamingCachePreference.setOnPreferenceChangeListener((preference, newValue) -> {
                boolean disabling = "0".equals(newValue) && !"0".equals(((ListPreference) preference).getValue());
                if (!disabling) return true;

                new MaterialAlertDialogBuilder(requireContext())
                        .setMessage(R.string.settings_streaming_cache_disable_message)
                        .setNegativeButton(android.R.string.cancel, null)
                        .setPositiveButton(R.string.settings_streaming_cache_disable_confirm, (dialog, which) -> {
                            ((ListPreference) preference).setValue("0");
                            // A pre-cache already running would go on writing into the cache that was just turned off.
                            QueuePreloader.INSTANCE.cancel();
                        })
                        .show();
                return false;
            });
        }
    }

    private void setAppLanguage() {
        ListPreference localePref = findPreference("language");
        if (localePref == null) return;

        Map<String, String> locales = UIUtil.getLangPreferenceDropdownEntries(requireContext());

        CharSequence[] entries = locales.keySet().toArray(new CharSequence[locales.size()]);
        CharSequence[] entryValues = locales.values().toArray(new CharSequence[locales.size()]);

        localePref.setEntries(entries);
        localePref.setEntryValues(entryValues);

        // The language in use is the truth: Android's own per-app language setting (API 33+) changes it
        // without touching the stored key. Bring the key in line, so the row and a backup both say what runs.
        String inUse = ThemeChoice.languageValueInUse(
                AppCompatDelegate.getApplicationLocales().toLanguageTags(),
                Arrays.asList(locales.values().toArray(new String[0])));
        if (inUse != null && !inUse.equals(localePref.getValue())) {
            localePref.setValue(inUse); // does not call the change listener below
        }

        String value = localePref.getValue();
        if ("default".equals(value)) {
            localePref.setSummary(requireContext().getString(R.string.settings_system_language));
        } else {
            localePref.setSummary(Locale.forLanguageTag(value).getDisplayName());
        }

        localePref.setOnPreferenceChangeListener((preference, newValue) -> {
            if ("default".equals(newValue)) {
                AppCompatDelegate.setApplicationLocales(LocaleListCompat.getEmptyLocaleList());
                preference.setSummary(requireContext().getString(R.string.settings_system_language));
            } else {
                LocaleListCompat appLocale = LocaleListCompat.forLanguageTags((String) newValue);
                AppCompatDelegate.setApplicationLocales(appLocale);
                preference.setSummary(Locale.forLanguageTag((String) newValue).getDisplayName());
            }
            return true;
        });
    }

    private void setMusicLibrary() {
        ListPreference libraryPref = (ListPreference) findPreference("active_music_folder_id");
        if (libraryPref == null) return;

        // Opening a ListPreference whose entries are still null throws, and the server folders are
        // asynchronous and may never arrive, so seed the one entry that needs no server.
        if (libraryPref.getEntries() == null) {
            libraryPref.setEntries(new CharSequence[]{getString(R.string.settings_music_library_all)});
            libraryPref.setEntryValues(new CharSequence[]{Preferences.MUSIC_FOLDER_ALL});
        }

        // The widget's own key is shared by every server, so left alone it would show whichever
        // library was picked last, anywhere. Load this server's choice in so the screen cannot
        // claim a filter that is not being applied.
        String activeMusicFolderId = Preferences.getActiveMusicFolderId();
        libraryPref.setValue(activeMusicFolderId != null ? activeMusicFolderId : Preferences.MUSIC_FOLDER_ALL);

        setMusicLibrarySummary(libraryPref);

        libraryPref.setOnPreferenceChangeListener((preference, newValue) -> {
            libraryPref.setValue((String) newValue);
            mainViewModel.setActiveMusicFolderId((String) newValue);
            // The name goes with the choice, so it can be shown while the list cannot load.
            int chosen = libraryPref.findIndexOfValue((String) newValue);
            CharSequence chosenName = chosen >= 0 && libraryPref.getEntries() != null ? libraryPref.getEntries()[chosen] : null;
            Preferences.setActiveMusicFolderName(Preferences.MUSIC_FOLDER_ALL.equals(newValue) || chosenName == null ? null : chosenName.toString());
            setMusicLibrarySummary(libraryPref);
            return true;
        });

        // onResume runs this on every return, and the call below is what fires the request, so ask
        // once per view. A failed load is then not retried until the screen is left and reopened,
        // which beats enqueueing another request and observer on every resume while a server is down.
        if (musicFoldersObserved) return;
        musicFoldersObserved = true;

        settingViewModel.getMusicFolders(getViewLifecycleOwner()).observe(getViewLifecycleOwner(), musicFolderObserver);

        // A list that never loaded (the screen was opened offline) is requested again when the app
        // is back online, once per reconnect; with a list there is nothing to ask.
        com.gesaracino.cithara.ui.section.ReconnectGate foldersGate =
                new com.gesaracino.cithara.ui.section.ReconnectGate(NetworkGraph.getOfflineMode().currentReconnects());
        NetworkGraph.getOfflineMode().reconnectsLiveData().observe(getViewLifecycleOwner(), count -> {
            if (count != null && foldersGate.backOnline(count)) {
                settingViewModel.reloadMusicFoldersIfMissing(getViewLifecycleOwner());
            }
        });
    }

    private final Observer<List<MusicFolder>> musicFolderObserver = new Observer<List<MusicFolder>>() {
        @Override
        public void onChanged(List<MusicFolder> folders) {
            ListPreference libraryPref = (ListPreference) findPreference("active_music_folder_id");
            if (libraryPref == null || folders == null) return;

            List<CharSequence> entries = new ArrayList<>();
            List<CharSequence> entryValues = new ArrayList<>();

            entries.add(getString(R.string.settings_music_library_all));
            entryValues.add(Preferences.MUSIC_FOLDER_ALL);

            List<String> ids = new ArrayList<>();
            for (MusicFolder folder : folders) {
                if (folder.getId() == null) continue;
                ids.add(folder.getId());
                entries.add(folder.getName() != null ? folder.getName() : folder.getId());
                entryValues.add(folder.getId());
            }

            libraryPref.setEntries(entries.toArray(new CharSequence[0]));
            libraryPref.setEntryValues(entryValues.toArray(new CharSequence[0]));

            // A stale choice (library removed, or no longer visible to this account) is dropped by
            // the shared rule, which every screen that receives the list applies.
            MusicFolderChoice.reconcile(folders, () -> {
                libraryPref.setValue(Preferences.MUSIC_FOLDER_ALL);
                mainViewModel.setActiveMusicFolderId(null);
            });

            musicFolderCount = ids.size();
            applyVisibilityRules();

            setMusicLibrarySummary(libraryPref);
        }
    };

    private void checkLanPlayback(SettingsVisibilityState state) {
        Preference lanPref = findPreference("lan_playback");
        if (lanPref != null) lanPref.setVisible(SettingsVisibility.isVisible(SettingsVisibility.LAN_PLAYBACK, state));
    }

    private void actionLanRemote() {
        SwitchPreference preference = findPreference(Preferences.LAN_REMOTE_ENABLED);
        if (preference == null) return;

        preference.setOnPreferenceChangeListener((pref, newValue) -> {
            if (!Boolean.TRUE.equals(newValue)) {
                // Turning it off ends whatever is running: a controlled device, an open pairing, the listener.
                com.gesaracino.cithara.lan.LanRemoteSession.disconnect();
                com.gesaracino.cithara.lan.LanReceiverService.Companion.closePairing();
                requireContext().stopService(new Intent(requireContext(), com.gesaracino.cithara.lan.LanReceiverService.class));
            }
            // Posted so the new value is saved before checkLanPlayback reads it.
            getListView().post(() -> {
                if (getView() != null) applyVisibilityRules();
            });
            return true;
        });
    }

    private void actionLanPlayback() {
        Preference preference = findPreference("lan_playback");
        if (preference == null) return;

        preference.setOnPreferenceClickListener(pref -> {
            startActivity(new Intent(requireContext(), com.gesaracino.cithara.lan.LanPlaybackActivity.class));
            return true;
        });
    }

    /**
     * Below two libraries there is nothing to choose between, so the setting is noise.
     *
     * Call applyVisibilityRules rather than this, including from the folder response. That method
     * resets every row to visible and runs these checks, so a row one of them hid is shown again
     * when it no longer applies, and a section left with no visible row is hidden with them.
     */
    private void checkMusicLibrary(SettingsVisibilityState state) {
        Preference libraryPref = findPreference("active_music_folder_id");
        if (libraryPref == null) return;

        // The rule (SettingsVisibility) keeps it visible while a filter is in force, and on an unknown count.
        libraryPref.setVisible(SettingsVisibility.isVisible(SettingsVisibility.ACTIVE_MUSIC_FOLDER_ID, state));
    }

    private void setMusicLibrarySummary(ListPreference libraryPref) {
        libraryPref.setSummary(getString(R.string.settings_music_library_summary_note, musicLibraryChoiceName(libraryPref)));
    }

    /** The chosen library as the row names it; the sentence about offline search is added by the caller. */
    private CharSequence musicLibraryChoiceName(ListPreference libraryPref) {
        CharSequence entry = libraryPref.getEntry();
        if (entry != null) {
            return entry;
        }

        // getEntry() is null while the value is not among the entries: the folder list has not
        // arrived, or it arrived without enough evidence to clear a stale id. Saying "all
        // libraries" would contradict what is still being sent, so name the folder as the user
        // last chose it, and only for a choice made before the name was kept, the id.
        String activeMusicFolderId = Preferences.getActiveMusicFolderId();
        String activeMusicFolderName = Preferences.getActiveMusicFolderName();
        return activeMusicFolderId != null
                ? (activeMusicFolderName != null ? activeMusicFolderName : activeMusicFolderId)
                : getString(R.string.settings_music_library_all);
    }

    private void setVersion() {
        Preference version = findPreference("version");
        if (version != null) version.setSummary(BuildConfig.VERSION_NAME + " · " + BuildConfig.FLAVOR);
    }

    /** The row shows whether Android lets the music play with the screen off, and opens the app's system page. Runs on every return, so it follows the change. */
    private void actionBackgroundPlayback() {
        Preference row = findPreference("background_playback");
        if (row == null) return;

        row.setSummary(BackgroundPlayback.current(requireContext()).getSummary());
        row.setOnPreferenceClickListener(preference -> {
            BackgroundPlayback.openSystemSettings(requireContext());
            return true;
        });
    }

    private void actionPermission() {
        Preference row = findPreference("permissions");
        if (row == null) return;

        row.setOnPreferenceClickListener( preference -> {
            Intent citharaIntent = new Intent(requireActivity(), LoginActivity.class);
            citharaIntent.putExtra("HIDE_TOPAPPBAR_LAYOUT", false);
            citharaIntent.putExtra("SELECT_FRAGMENT", LoginActivity.PERMISSIONS_FRAGMENT);
            startActivity(citharaIntent);
            return true;
        });
    }

    private void actionBackup() {
        Preference row = findPreference("backups");
        if (row == null) return;

        row.setOnPreferenceClickListener( preference -> {
            Intent citharaIntent = new Intent(requireActivity(), LoginActivity.class);
            citharaIntent.putExtra("HIDE_TOPAPPBAR_LAYOUT", false);
            citharaIntent.putExtra("SELECT_FRAGMENT", LoginActivity.BACKUPS_FRAGMENT);
            startActivity(citharaIntent);
            return true;
        });
    }

    private void actionTheme() {
        Preference row = findPreference("theme");
        if (row == null) return;

        // The current choice, refreshed on every return from the editor. Before Android 12 the colours
        // cannot be chosen, so only the mode is shown.
        String[] modeTitles = getResources().getStringArray(R.array.theme_list_titles);
        String[] modeValues = getResources().getStringArray(R.array.theme_list_values);
        String modeTitle = ThemeChoice.modeTitle(Preferences.getTheme(), modeTitles, modeValues);
        String sourceLabel = null;
        if (ThemeChoice.supportsColorChoice()) {
            switch (ThemeChoice.colorSource(Preferences.isDynamicColorAccent(), Preferences.getColorAccent())) {
                case WALLPAPER:
                    sourceLabel = getString(R.string.settings_theme_source_wallpaper);
                    break;
                case CUSTOM:
                    sourceLabel = getString(R.string.settings_theme_source_custom);
                    break;
                default:
                    sourceLabel = getString(R.string.settings_theme_source_default);
            }
        }
        row.setSummary(ThemeChoice.summary(modeTitle, sourceLabel, getString(R.string.settings_theme_summary)));

        row.setOnPreferenceClickListener( preference -> {
            Intent citharaIntent = new Intent(requireActivity(), LoginActivity.class);
            citharaIntent.putExtra("HIDE_TOPAPPBAR_LAYOUT", false);
            citharaIntent.putExtra("SELECT_FRAGMENT", LoginActivity.THEMES_FRAGMENT);
            startActivity(citharaIntent);
            return true;
        });
    }

    private void actionScan() {
        Preference scan = findPreference("scan_library");
        if (scan == null) return;

        scan.setOnPreferenceClickListener(preference -> {
            settingViewModel.launchScan(new ScanCallback() {
                @Override
                public void onFailed(ActionResult result) {
                    onFailed(result, null);
                }

                @Override
                public void onFailed(ActionResult result, @Nullable Integer errorCode) {
                    if (getView() == null) return;
                    // Not an administrator, not supported, offline or failed, in words: the exception's own text is never shown.
                    setScanSummary(getString(LegacyActionMessages.scanText(result, errorCode)));
                }

                @Override
                public void onRequested() {
                    if (getView() == null) return;
                    setScanSummary(getString(R.string.scan_requested));
                }

                @Override
                public void onSuccess(boolean isScanning, @Nullable Long count) {
                    if (getView() == null) return;
                    setScanSummary(scanResultText(isScanning, count));
                    if (isScanning) scheduleScanStatusPoll();
                }
            });

            return true;
        });
    }

    /**
     * The summary of "Scan library". The count is optional in the answer: while a scan runs it
     * is "counting" (or "Scanning…" without a count); once the scan has finished it is "Scan
     * finished", with the number of songs when the server sent one.
     */
    private String scanResultText(boolean isScanning, @Nullable Long count) {
        int shown = count == null ? 0 : (int) Math.min(count, Integer.MAX_VALUE);
        switch (LegacyActionMessages.scanStateOf(isScanning, count)) {
            case RUNNING_WITH_COUNT:
                return getResources().getQuantityString(R.plurals.settings_scan_result_plural, shown, count);
            case RUNNING:
                return getString(R.string.scan_running_no_count);
            case FINISHED_WITH_COUNT:
                return getResources().getQuantityString(R.plurals.settings_scan_finished_plural, shown, count);
            default:
                return getString(R.string.scan_finished);
        }
    }

    private void setScanSummary(CharSequence summary) {
        Preference scan = findPreference("scan_library");
        if (scan != null) scan.setSummary(summary);
    }

    private void actionSyncStarredTracks() {
        Preference sync = findPreference("sync_starred_tracks_for_offline_use");
        if (sync == null) return;

        sync.setOnPreferenceChangeListener((preference, newValue) -> {
            if (newValue instanceof Boolean) {
                if ((Boolean) newValue) {
                    new StarredSyncDialog().show(getChildFragmentManager(), null);
                }
            }
            return true;
        });
    }

    private void actionSyncStarredAlbums() {
        Preference sync = findPreference("sync_starred_albums_for_offline_use");
        if (sync == null) return;

        sync.setOnPreferenceChangeListener((preference, newValue) -> {
            if (newValue instanceof Boolean) {
                if ((Boolean) newValue) {
                    new StarredAlbumSyncDialog().show(getChildFragmentManager(), null);
                }
            }
            return true;
        });
    }

    private void actionSyncStarredArtists() {
        Preference sync = findPreference("sync_starred_artists_for_offline_use");
        if (sync == null) return;

        sync.setOnPreferenceChangeListener((preference, newValue) -> {
            if (newValue instanceof Boolean) {
                if ((Boolean) newValue) {
                    new StarredArtistSyncDialog().show(getChildFragmentManager(), null);
                }
            }
            return true;
        });
    }

    private void actionChangeStreamingCacheStorage() {
        Preference storage = findPreference(StreamingCacheStorageRow.KEY);
        if (storage == null) return;

        StreamingCacheStorageRow.bind(storage, () -> StreamingCacheStorage.hasCard(requireContext()), () -> {
            StreamingCacheStorageDialog dialog = new StreamingCacheStorageDialog(new DialogClickCallback() {
                @Override
                public void onPositiveClick() {
                    storage.setSummary(R.string.streaming_cache_storage_external_dialog_positive_button);
                }

                @Override
                public void onNegativeClick() {
                    storage.setSummary(R.string.streaming_cache_storage_internal_dialog_negative_button);
                }
            });
            dialog.show(activity.getSupportFragmentManager(), null);
        }, () -> ActionFeedback.show(getActivity(), R.string.settings_streaming_cache_storage_no_card));
    }

    private void actionChangeDownloadStorage() {
        Preference storage = findPreference("download_storage");
        if (storage == null) return;

        storage.setOnPreferenceClickListener(preference -> {
            if (!downloadStorageChanging) {
                new DownloadStorageDialog().show(getChildFragmentManager(), null);
            }
            return true;
        });
    }

    /**
     * The answer of the storage dialog. The folder option opens the folder picker, even when it is
     * the one in use (that is how the folder is changed); nothing changes until a folder is picked.
     * The app's own storage only matters when a folder is in use now.
     */
    private void onDownloadStorageChosen(int choice) {
        if (choice == DownloadStorage.DIRECTORY) {
            Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
            intent.addFlags(Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
                    | Intent.FLAG_GRANT_READ_URI_PERMISSION
                    | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
            directoryPickerLauncher.launch(intent);
        } else if (DownloadStorage.isDirectory(Preferences.getDownloadDirectoryUri())) {
            requestDownloadStorageChange(null);
        } else {
            ActionFeedback.show(getActivity(), R.string.settings_download_storage_same_app);
        }
    }

    /**
     * A storage was chosen. Switching deletes every download, so the same storage changes nothing,
     * and a different one asks first, naming how many downloads go (none: no question).
     */
    private void requestDownloadStorageChange(@Nullable String directoryUri) {
        if (downloadStorageChanging) return;
        String currentUri = Preferences.getDownloadDirectoryUri();
        if (DownloadStorage.sameStorage(currentUri, directoryUri)) {
            ActionFeedback.show(getActivity(), sameStorageMessage(directoryUri));
            return;
        }

        // The count is a database query, so it is read off the main thread.
        new Thread(() -> {
            int count = new DownloadRepository().getAllDownloadsOfEveryServer().size();
            new Handler(Looper.getMainLooper()).post(() -> {
                if (!isAdded()) return;
                switch (DownloadStorage.decide(currentUri, directoryUri, count)) {
                    case CONFIRM:
                        new MaterialAlertDialogBuilder(requireContext())
                                .setTitle(R.string.settings_download_storage_switch_title)
                                .setMessage(getResources().getQuantityString(
                                        R.plurals.settings_download_storage_switch_message, count, count))
                                .setNegativeButton(android.R.string.cancel, null)
                                .setPositiveButton(R.string.settings_download_storage_switch_confirm,
                                        (dialog, which) -> changeDownloadStorage(directoryUri))
                                .show();
                        break;
                    case SWITCH:
                        changeDownloadStorage(directoryUri);
                        break;
                    default:
                        ActionFeedback.show(getActivity(), sameStorageMessage(directoryUri));
                }
            });
        }, "DownloadStorageCount").start();
    }

    /** "Already using this folder" is only true for a folder; the app's own storage has its own text. */
    @StringRes
    private static int sameStorageMessage(@Nullable String directoryUri) {
        return directoryUri == null || directoryUri.isEmpty()
                ? R.string.settings_download_storage_same_app
                : R.string.settings_download_storage_same_folder;
    }

    /**
     * Deletes the downloads and then stores the new place, off the main thread: a folder is emptied
     * file by file, which takes a while. A folder, or null for the app's own storage.
     */
    private void changeDownloadStorage(@Nullable String directoryUri) {
        if (downloadStorageChanging) return;
        downloadStorageChanging = true;

        Context appContext = requireContext().getApplicationContext();
        ActionFeedback.show(getActivity(), R.string.settings_download_storage_changing);
        new Thread(() -> {
            try {
                DownloadStorage.change(appContext, directoryUri);
            } finally {
                new Handler(Looper.getMainLooper()).post(() -> {
                    downloadStorageChanging = false;
                    if (isAdded() && getPreferenceScreen() != null) {
                        checkStorage();
                        ActionFeedback.show(getActivity(), R.string.settings_download_storage_changed);
                    }
                });
            }
        }, "DownloadStorageChange").start();
    }

    private void actionSetSongPreloadBuffer() {
        ListPreference pref = findPreference("song_preload_buffer");
        if (pref == null) return;

        Resources res = getResources();

        String[] titles = res.getStringArray(R.array.song_preload_buffer_titles);
        String[] values = res.getStringArray(R.array.song_preload_buffer_values);

        final int DEFAULT_IDX = 2; // 60 seconds

        // A summary provider is asked again as soon as the value changes, so the row shows the new choice
        // without reopening the page (a plain setSummary here only ran when the page resumed).
        pref.setSummaryProvider((Preference.SummaryProvider<ListPreference>) preference -> {
            int valueIdx = Arrays.asList(values).indexOf(preference.getValue());
            int titleIdx = (valueIdx == -1) ? DEFAULT_IDX : valueIdx;
            return getString(R.string.settings_song_preload_buffer_summary_applies, titles[titleIdx]);
        });
    }

    /**
     * The pre-cache and cover-cache rows show their chosen value and, in the same text, what they do or when a
     * new value applies. The XML summary is the same text without the value, for the search and for the first draw.
     * A summary provider is asked again as soon as the value changes.
     */
    private void actionSetCacheSummaries() {
        ListPreference precache = findPreference("precache_tracks_count");
        if (precache != null) {
            precache.setSummaryProvider((Preference.SummaryProvider<ListPreference>) preference -> {
                CharSequence entry = preference.getEntry();
                if (entry == null) return getString(R.string.settings_precache_tracks_summary);
                return getString(R.string.settings_precache_tracks_summary_applies, entry);
            });
        }

        ListPreference coverCache = findPreference("image_cache_size");
        if (coverCache != null) {
            coverCache.setSummaryProvider((Preference.SummaryProvider<ListPreference>) preference -> {
                CharSequence entry = preference.getEntry();
                if (entry == null) return getString(R.string.settings_covers_cache_summary_hint);
                return getString(R.string.settings_covers_cache_summary_applies, entry);
            });
        }
    }

    /**
     * The pre-amp slider shows a bare number, so the row's text starts with the value and its unit, followed by
     * the explanation (the same text the XML and the search use). The provider is asked again on every change.
     */
    private void actionSetPreampSummary() {
        SeekBarPreference preamp = findPreference("loudness_preamp");
        if (preamp == null) return;
        preamp.setSummaryProvider((Preference.SummaryProvider<SeekBarPreference>) preference ->
                getString(R.string.settings_loudness_preamp_db, preference.getValue()) + "\n"
                        + getString(R.string.settings_loudness_preamp_warning_summary));
    }

    private void actionDeleteDownloadStorage() {
        Preference delete = findPreference("delete_download_storage");
        if (delete == null) return;

        delete.setOnPreferenceClickListener(preference -> {
            DeleteDownloadStorageDialog dialog = new DeleteDownloadStorageDialog();
            dialog.show(activity.getSupportFragmentManager(), null);
            return true;
        });
    }

    private void actionAutoDownloadLyrics() {
        SwitchPreference preference = findPreference("auto_download_lyrics");
        if (preference == null) {
            return;
        }

        preference.setChecked(Preferences.isAutoDownloadLyricsEnabled());
        preference.setOnPreferenceChangeListener((pref, newValue) -> {
            if (newValue instanceof Boolean) {
                Preferences.setAutoDownloadLyricsEnabled((Boolean) newValue);
            }
            return true;
        });
    }

    private void scheduleScanStatusPoll() {
        scanStatusHandler.removeCallbacksAndMessages(null);
        scanStatusHandler.postDelayed(this::getScanStatus, SCAN_STATUS_POLL_INTERVAL_MS);
    }

    private void getScanStatus() {
        settingViewModel.getScanStatus(new ScanCallback() {
            @Override
            public void onFailed(ActionResult result) {
                if (getView() == null) return;
                setScanSummary(getString(LegacyActionMessages.scanStatusText()));
            }

            @Override
            public void onSuccess(boolean isScanning, @Nullable Long count) {
                if (getView() == null) return;
                setScanSummary(scanResultText(isScanning, count));
                if (isScanning) scheduleScanStatusPoll();
            }
        });
    }

    private void actionKeepScreenOn() {
        Preference keepScreenOn = findPreference("always_on_display");
        if (keepScreenOn == null) return;

        keepScreenOn.setOnPreferenceChangeListener((preference, newValue) -> {
            if (newValue instanceof Boolean) {
                if ((Boolean) newValue) {
                    activity.getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                } else {
                    activity.getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                }
            }
            return true;
        });
    }

    private final ServiceConnection serviceConnection = new ServiceConnection() {
        @Override
        public void onServiceConnected(ComponentName name, IBinder service) {
            mediaServiceBinder = (MediaService.LocalBinder) service;
            isServiceBound = true;
            if (pendingEqualizerReload) {
                mediaServiceBinder.reloadEqualizer();
                pendingEqualizerReload = false;
            }
            applyVisibilityRules();
        }

        @Override
        public void onServiceDisconnected(ComponentName name) {
            mediaServiceBinder = null;
            isServiceBound = false;
        }
    };

    private void bindMediaService() {
        Intent intent = new Intent(requireActivity(), MediaService.class);
        intent.setAction(MediaService.ACTION_BIND_EQUALIZER);
        requireActivity().bindService(intent, serviceConnection, Context.BIND_AUTO_CREATE);
        isServiceBound = true;
    }

    private void actionEqualizerSelector() {
        final ListPreference selectedEqualizer = findPreference("selected_equalizer");
        if (selectedEqualizer != null) {
            selectedEqualizer.setSummary(selectedEqualizer.getEntry());
            selectedEqualizer.setOnPreferenceChangeListener(
                    (preference, newValue) -> {
                        String newValStr = (String) newValue;
                        int idx = selectedEqualizer.findIndexOfValue(newValStr);
                        CharSequence newEntry = "";
                        if (idx >= 0 && selectedEqualizer.getEntries() != null) {
                            newEntry = selectedEqualizer.getEntries()[idx];
                        }
                        selectedEqualizer.setSummary(newEntry);
                        Preferences.setSelectedEqualizer(newValStr);

                        checkSystemEqualizer(visibilityState());

                        if (mediaServiceBinder != null) {
                            mediaServiceBinder.reloadEqualizer();
                        } else {
                            pendingEqualizerReload = true;
                        }
                        return true;
                    });
        }
    }

    private void actionParametricEqImport() {
        Preference importPref = findPreference("parametric_eq_import");
        if (importPref == null) return;

        String text = Preferences.getParametricEqProfile();
        ParametricProfile profile = text != null ? ParametricProfile.parse(text) : null;
        if (profile != null) {
            double preampDb = profile.getPreampDb();
            importPref.setSummary(getString(preampDb > 0
                            ? R.string.settings_parametric_eq_summary_louder
                            : R.string.settings_parametric_eq_summary,
                    Preferences.getParametricEqName(),
                    String.format(Locale.getDefault(), "%.1f", Math.abs(preampDb))));
        }

        importPref.setOnPreferenceClickListener(preference -> {
            parametricEqPickerLauncher.launch(new String[]{"text/*", "application/octet-stream"});
            return true;
        });
    }

    private void importParametricEq(Uri uri) {
        String text = readParametricEqFile(uri);
        ParametricProfile profile = text != null ? ParametricProfile.parse(text) : null;
        if (profile == null) {
            int message = text != null && ParametricProfile.isPerEarExport(text)
                    ? R.string.settings_parametric_eq_per_ear
                    : R.string.settings_parametric_eq_invalid;
            ActionFeedback.show(getActivity(), message);
            return;
        }

        String name = displayName(uri);
        Preferences.setParametricEqProfile(profile.toText(), name);
        if (mediaServiceBinder != null) {
            mediaServiceBinder.reloadEqualizer();
        } else {
            pendingEqualizerReload = true;
        }
        actionParametricEqImport();
        ActionFeedback.show(getActivity(), getString(R.string.settings_parametric_eq_imported, name));
    }

    private String readParametricEqFile(Uri uri) {
        try (InputStream in = requireContext().getContentResolver().openInputStream(uri)) {
            if (in == null) return null;
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            byte[] buffer = new byte[4096];
            int read;
            while ((read = in.read(buffer)) != -1 && bytes.size() <= PARAMETRIC_EQ_MAX_BYTES) {
                bytes.write(buffer, 0, read);
            }
            return bytes.size() <= PARAMETRIC_EQ_MAX_BYTES
                    ? new String(bytes.toByteArray(), StandardCharsets.UTF_8)
                    : null;
        } catch (IOException | SecurityException e) {
            return null;
        }
    }

    private String displayName(Uri uri) {
        String name = DocumentFile.fromSingleUri(requireContext(), uri).getName();
        if (name == null) name = uri.getLastPathSegment();
        if (name == null) name = "AutoEq";
        int dot = name.lastIndexOf('.');
        return dot > 0 ? name.substring(0, dot) : name;
    }

    private void actionBuiltinEqualizer() {
        Preference appEqualizer = findPreference("builtin_equalizer");
        if (appEqualizer != null) {
            appEqualizer.setOnPreferenceClickListener(preference -> {
                NavController navController = NavHostFragment.findNavController(this);
                NavOptions navOptions = new NavOptions.Builder()
                        .setLaunchSingleTop(true)
                        .setPopUpTo(R.id.equalizerFragment, true)
                        .build();
                activity.setBottomNavigationBarVisibility(true);
                activity.setBottomSheetVisibility(true);
                navController.navigate(R.id.equalizerFragment, null, navOptions);
                return true;
            });
        }
    }

    @Override
    public void onPause() {
        super.onPause();
        if (isServiceBound) {
            requireActivity().unbindService(serviceConnection);
            isServiceBound = false;
            mediaServiceBinder = null;
        }
    }
}
