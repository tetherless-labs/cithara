package com.gesaracino.cithara.ui.fragment;

import android.content.res.Configuration;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.MenuItem;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;

import androidx.activity.OnBackPressedCallback;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.widget.SearchView;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.fragment.app.Fragment;
import androidx.fragment.app.FragmentManager;
import androidx.preference.PreferenceFragmentCompat;
import androidx.preference.PreferenceScreen;

import com.gesaracino.cithara.R;
import com.gesaracino.cithara.databinding.FragmentSettingsBinding;
import com.gesaracino.cithara.ui.activity.MainActivity;
import com.gesaracino.cithara.ui.navigation.ScreenTransitionHost;
import com.gesaracino.cithara.ui.navigation.ScreenTransitions;
import com.gesaracino.cithara.ui.settings.HiddenRule;
import com.gesaracino.cithara.ui.settings.SettingsNode;
import com.gesaracino.cithara.ui.settings.SettingsSearchIndex;
import com.gesaracino.cithara.ui.settings.SettingsVisibility;
import com.gesaracino.cithara.ui.settings.SettingsVisibilityState;
import com.gesaracino.cithara.viewmodel.SettingViewModel;
import androidx.lifecycle.ViewModelProvider;
import com.gesaracino.cithara.util.Preferences;

/**
 * The Settings screen: a toolbar over one page at a time. The main list is the first page; each
 * of its rows opens a page of its own on top of it (a child back stack, so back goes to the list
 * first and leaves Settings from there). The search shows its results in place of the page.
 */
public class SettingsFragment extends Fragment implements ScreenTransitionHost {

    private static final String BACK_STACK_PAGE = "settings_page";
    private static final String BACK_STACK_SEARCH = "settings_search";

    // Navigation arguments: open this page, scrolled to this setting, once the screen is created.
    private static final String ARG_OPEN_PAGE = "settings_open_page";
    private static final String ARG_OPEN_PAGE_TITLE = "settings_open_page_title";
    private static final String ARG_OPEN_SCROLL_TO = "settings_open_scroll_to";

    private MainActivity activity;
    private FragmentSettingsBinding bind;
    private boolean isLandscape;

    private OnBackPressedCallback backCallback;
    private final FragmentManager.OnBackStackChangedListener backStackListener = this::onChildBackStackChanged;

    // The preference tree of the main list, which holds every page. The search reads it.
    private PreferenceScreen mainListScreen;

    // True while the code, rather than the user, opens or closes the toolbar's search field.
    private boolean syncingSearchUi = false;

    /**
     * Arguments for navigating to this screen so that it opens {@code pageKey} (a {@code page_*}
     * key, with its toolbar {@code title}) scrolled to the setting {@code scrollToKey}, as if the
     * user had followed a search result. Without arguments it opens on the main list.
     */
    @NonNull
    public static Bundle openPageArguments(@NonNull String pageKey, @NonNull CharSequence title, @Nullable String scrollToKey) {
        Bundle args = new Bundle();
        args.putString(ARG_OPEN_PAGE, pageKey);
        args.putCharSequence(ARG_OPEN_PAGE_TITLE, title);
        args.putString(ARG_OPEN_SCROLL_TO, scrollToKey);
        return args;
    }

    @Override
    public void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        activity = (MainActivity) getActivity();

        int orientation = getResources().getConfiguration().orientation;
        isLandscape = orientation == Configuration.ORIENTATION_LANDSCAPE;

    }

    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, ViewGroup container, Bundle savedInstanceState) {
        bind = FragmentSettingsBinding.inflate(inflater,container,false);
        View view = bind.getRoot();

        initAppBar();

        return view;

    }

    @Override
    public void onViewCreated(@NonNull View view,
                              @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);

        // Add the main list only the first time. After a rotation or a process restart the child
        // fragment manager brings back whatever was open, a page or the search included.
        if (savedInstanceState == null) {
            SettingsContainerFragment prefFragment = new SettingsContainerFragment();
            ScreenTransitions.applyToPage(requireContext(), prefFragment, ScreenTransitions.PageRole.ROOT);

            // Use the child fragment manager so the PreferenceFragment is scoped to this fragment
            getChildFragmentManager()
                    .beginTransaction()
                    .replace(R.id.settings_container, prefFragment)
                    .setReorderingAllowed(true)   // optional but recommended
                    .commit();

            // After the fragment is laid out, so the main list is in place before the page goes on top of it.
            view.post(this::openRequestedPage);
        }

        // Added after the navigation component's own back handling, so it runs first.
        backCallback = new OnBackPressedCallback(getChildFragmentManager().getBackStackEntryCount() > 0) {
            @Override
            public void handleOnBackPressed() {
                getChildFragmentManager().popBackStack();
            }
        };
        requireActivity().getOnBackPressedDispatcher().addCallback(getViewLifecycleOwner(), backCallback);
        getChildFragmentManager().addOnBackStackChangedListener(backStackListener);

        updateToolbarTitle();
        // The toolbar is not attached yet; the search field can only be expanded once it is.
        view.post(this::syncSearchUi);
    }

    /** Opens the page the navigation asked for, on top of the main list, once. */
    private void openRequestedPage() {
        Bundle arguments = getArguments();
        String pageKey = arguments == null ? null : arguments.getString(ARG_OPEN_PAGE);
        if (pageKey == null || !isAdded() || bind == null) return;
        CharSequence title = arguments.getCharSequence(ARG_OPEN_PAGE_TITLE);
        String scrollTo = arguments.getString(ARG_OPEN_SCROLL_TO);
        // The arguments outlive the view (coming back from another screen), the request does not.
        arguments.remove(ARG_OPEN_PAGE);
        arguments.remove(ARG_OPEN_PAGE_TITLE);
        arguments.remove(ARG_OPEN_SCROLL_TO);
        // The main list goes first, so back from the page lands on it.
        openPage(pageKey, title, scrollTo);
    }

    @Override
    public void onDestroy() {
        mainListScreen = null;
        super.onDestroy();
    }

    @Override
    public void onDestroyView() {
        getChildFragmentManager().removeOnBackStackChangedListener(backStackListener);
        backCallback = null;
        super.onDestroyView();
    }

    @Override
    public void onStart() {
        super.onStart();
        activity.setBottomNavigationBarVisibility(false);
        activity.setBottomSheetVisibility(false);
        activity.setNavigationDrawerLock(true);
        activity.setSystemBarsVisibility(!isLandscape);
    }

    @Override
    public void onStop() {
        super.onStop();
        activity.setBottomSheetVisibility(true);
        if (com.gesaracino.cithara.navigation.NavigationLayoutPolicy.decide(isLandscape,
                Preferences.getHideBottomNavbarOnPortrait(),
                Preferences.getEnableDrawerOnPortrait()).getDrawerUnlocked()) {
            activity.setNavigationDrawerLock(false);
        }
    }

    private void initAppBar() {
        bind.settingsToolbar.inflateMenu(R.menu.settings_menu);
        MenuItem searchItem = bind.settingsToolbar.getMenu().findItem(R.id.action_search);
        if (searchItem != null) {
            // The search opens from the bar on the main list; the toolbar only shows the field while it is open.
            searchItem.setVisible(false);
            searchItem.setOnActionExpandListener(new MenuItem.OnActionExpandListener() {
                @Override
                public boolean onMenuItemActionExpand(@NonNull MenuItem item) {
                    return true;
                }

                @Override
                public boolean onMenuItemActionCollapse(@NonNull MenuItem item) {
                    // The user closed the field with its own back arrow.
                    if (!syncingSearchUi && isSearchOpen()) {
                        getChildFragmentManager().popBackStack();
                    }
                    return true;
                }
            });

            SearchView searchView = (SearchView) searchItem.getActionView();
            if (searchView != null) {
                searchView.setMaxWidth(Integer.MAX_VALUE);
                searchView.setIconifiedByDefault(false);
                searchView.setQueryHint(getString(R.string.settings_search_hint));

                ImageView searchMagIcon = searchView.findViewById(androidx.appcompat.R.id.search_mag_icon);
                if (searchMagIcon != null) {
                    searchMagIcon.setImageDrawable(null);
                    searchMagIcon.setVisibility(View.GONE);
                }
                searchView.setOnQueryTextListener(new SearchView.OnQueryTextListener() {
                    @Override
                    public boolean onQueryTextSubmit(String query) {
                        updateSearchQuery(query);
                        return true;
                    }

                    @Override
                    public boolean onQueryTextChange(String newText) {
                        updateSearchQuery(newText);
                        return true;
                    }
                });
            }
        }
        bind.settingsToolbar.setNavigationOnClickListener(v -> {
            if (getChildFragmentManager().getBackStackEntryCount() > 0) {
                getChildFragmentManager().popBackStack();
            } else {
                activity.navController.navigateUp();
            }
        });
    }

    private void updateSearchQuery(String query) {
        Fragment top = topFragment();
        if (top instanceof SettingsSearchFragment) {
            ((SettingsSearchFragment) top).setQuery(query == null ? "" : query);
        }
    }

    @Nullable
    private Fragment topFragment() {
        return getChildFragmentManager().findFragmentById(R.id.settings_container);
    }

    private boolean isSearchOpen() {
        return topFragment() instanceof SettingsSearchFragment;
    }

    private void onChildBackStackChanged() {
        if (backCallback != null) {
            backCallback.setEnabled(getChildFragmentManager().getBackStackEntryCount() > 0);
        }
        updateToolbarTitle();
        syncSearchUi();
    }

    /** The title of the page that is open, or "Settings" on the main list. */
    void updateToolbarTitle() {
        if (bind == null) return;
        Fragment top = topFragment();
        CharSequence title = null;
        if (top instanceof SettingsContainerFragment && top.getArguments() != null
                && top.getArguments().getString(PreferenceFragmentCompat.ARG_PREFERENCE_ROOT) != null) {
            title = ((SettingsContainerFragment) top).pageTitle();
        }
        bind.settingsToolbar.setTitle(title != null ? title : getString(R.string.menu_settings_button));
    }

    /** Makes the toolbar match the child back stack: the search field while the search is open, the back arrow otherwise. */
    private void syncSearchUi() {
        if (bind == null) return;
        MenuItem searchItem = bind.settingsToolbar.getMenu().findItem(R.id.action_search);
        if (searchItem == null) return;
        SearchView searchView = (SearchView) searchItem.getActionView();

        syncingSearchUi = true;
        try {
            Fragment top = topFragment();
            if (top instanceof SettingsSearchFragment) {
                if (!searchItem.isActionViewExpanded()) {
                    searchItem.setVisible(true);
                    searchItem.expandActionView();
                    if (searchView != null) {
                        searchView.setQuery(((SettingsSearchFragment) top).getCurrentQuery(), false);
                        searchView.requestFocus();
                        searchView.post(() -> {
                            if (isAdded()) {
                                WindowCompat.getInsetsController(requireActivity().getWindow(), searchView)
                                        .show(WindowInsetsCompat.Type.ime());
                            }
                        });
                    }
                }
                // The field has a back arrow of its own while it is expanded.
                bind.settingsToolbar.setNavigationIcon(null);
            } else {
                if (searchItem.isActionViewExpanded()) {
                    searchItem.collapseActionView();
                    hideKeyboard();
                }
                searchItem.setVisible(false);
                bind.settingsToolbar.setNavigationIcon(R.drawable.ic_arrow_back);
            }
        } finally {
            syncingSearchUi = false;
        }
    }

    private void hideKeyboard() {
        if (!isAdded() || bind == null) return;
        WindowCompat.getInsetsController(requireActivity().getWindow(), bind.getRoot())
                .hide(WindowInsetsCompat.Type.ime());
    }

    /**
     * Opens a page on top of the one showing. {@code scrollToKey} is a setting on that page to
     * bring into view and flash, or null.
     */
    void openPage(@Nullable String pageKey, @Nullable CharSequence title, @Nullable String scrollToKey) {
        if (pageKey == null) return;
        FragmentManager fm = getChildFragmentManager();
        // A double tap must not stack the same page twice.
        fm.executePendingTransactions();
        Fragment top = fm.findFragmentById(R.id.settings_container);
        if (top instanceof SettingsContainerFragment
                && pageKey.equals(top.getArguments() == null ? null
                : top.getArguments().getString(PreferenceFragmentCompat.ARG_PREFERENCE_ROOT))) {
            return;
        }

        Bundle args = new Bundle();
        args.putString(PreferenceFragmentCompat.ARG_PREFERENCE_ROOT, pageKey);
        args.putCharSequence(SettingsContainerFragment.ARG_TITLE, title);
        if (scrollToKey != null) {
            args.putString(SettingsContainerFragment.ARG_SCROLL_TO, scrollToKey);
        }
        SettingsContainerFragment page = new SettingsContainerFragment();
        page.setArguments(args);
        ScreenTransitions.applyToPage(requireContext(), page, ScreenTransitions.PageRole.PAGE);

        fm.beginTransaction()
                .setReorderingAllowed(true)
                .replace(R.id.settings_container, page)
                .addToBackStack(BACK_STACK_PAGE)
                .commit();
    }

    /** Opens the search, from the bar on the main list. */
    void enterSearch() {
        FragmentManager fm = getChildFragmentManager();
        fm.executePendingTransactions();
        if (isSearchOpen()) return;
        SettingsSearchFragment search = new SettingsSearchFragment();
        ScreenTransitions.applyToPage(requireContext(), search, ScreenTransitions.PageRole.PAGE);
        fm.beginTransaction()
                .setReorderingAllowed(true)
                .replace(R.id.settings_container, search)
                .addToBackStack(BACK_STACK_SEARCH)
                .commit();
    }

    /** Closes the search and opens the page of the result at its setting. */
    void openSearchResult(@NonNull SettingsSearchIndex.Entry entry) {
        hideKeyboard();
        getChildFragmentManager().popBackStackImmediate();
        // A row the page hides now is not there to scroll to: the page opens at the row that controls it.
        openPage(entry.getPageKey(), entry.getPageTitle(), entry.getScrollKey());
    }

    /**
     * Whether the page hides {@code key} at the moment, and why: the same rules the page applies,
     * read from the same state. Null for a row that shows.
     */
    @Nullable
    HiddenRule searchHiddenRule(@NonNull String key) {
        SettingViewModel settingViewModel = new ViewModelProvider(requireActivity()).get(SettingViewModel.class);
        SettingsVisibilityState state = new SettingsVisibilityState(
                Preferences.getSelectedEqualizer(),
                Preferences.isServerLogEnabled(),
                Preferences.isLanRemoteEnabled(),
                settingViewModel.getKnownMusicFolderCount(),
                Preferences.getActiveMusicFolderId() != null);
        return SettingsVisibility.hiddenRule(key, state);
    }

    /** Called by the main list when it has read its preferences, which the search reads too. */
    void setMainListScreen(@Nullable PreferenceScreen screen) {
        mainListScreen = screen;
    }

    /**
     * Every setting of every page, as the search reads it: the tree of the main list, flavor rules
     * applied. Null if the main list has not been created.
     */
    @Nullable
    SettingsNode searchRoot() {
        return mainListScreen == null ? null : SettingsNode.from(mainListScreen);
    }
}
