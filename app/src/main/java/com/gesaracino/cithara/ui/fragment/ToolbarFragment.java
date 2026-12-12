package com.gesaracino.cithara.ui.fragment;

import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.Menu;
import android.view.MenuInflater;
import android.view.MenuItem;
import android.view.View;
import android.view.ViewGroup;
import android.widget.PopupMenu;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.ViewModelProvider;
import androidx.media3.common.util.UnstableApi;

import com.gesaracino.cithara.R;
import com.gesaracino.cithara.core.network.ConnectionStatus;
import com.gesaracino.cithara.core.network.NetworkGraph;
import com.gesaracino.cithara.ui.offline.OfflineStatusText;
import com.gesaracino.cithara.databinding.FragmentToolbarBinding;
import com.gesaracino.cithara.subsonic.models.MusicFolder;
import com.gesaracino.cithara.ui.activity.MainActivity;
import com.gesaracino.cithara.ui.offline.OfflineStatusChip;
import com.gesaracino.cithara.util.Flavors;
import com.gesaracino.cithara.util.MusicFolderChoice;
import com.gesaracino.cithara.util.MusicFolderUtil;
import com.gesaracino.cithara.util.Preferences;
import com.gesaracino.cithara.viewmodel.LibraryViewModel;
import com.gesaracino.cithara.viewmodel.MainViewModel;
import com.gesaracino.cithara.upnp.UpnpRouteSetup;

import java.util.ArrayList;
import java.util.List;

@UnstableApi
public class ToolbarFragment extends Fragment {
    private static final String TAG = "ToolbarFragment";

    private static final int MUSIC_LIBRARY_MENU_GROUP = 1;
    private static final int ALL_LIBRARIES_ITEM_ID = 0;
    private static final int NO_CHECKED_ITEM = -1;

    private FragmentToolbarBinding bind;
    private MainActivity activity;
    private LibraryViewModel libraryViewModel;
    private MainViewModel mainViewModel;

    private final List<MusicFolder> musicFolders = new ArrayList<>();

    private String serverName;

    // Actually offline (no network, or the server unreachable): gates the library menu.
    private boolean offline;

    // What the chip shows now, or null when it is hidden. Follows OfflineChipFeed.
    @Nullable
    private ConnectionStatus chipStatus;

    public ToolbarFragment() {
        // Required empty public constructor
    }

    @Override
    public void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setHasOptionsMenu(true);
    }

    @Override
    public void onCreateOptionsMenu(@NonNull Menu menu, @NonNull MenuInflater inflater) {
        super.onCreateOptionsMenu(menu, inflater);
        inflater.inflate(R.menu.main_page_menu, menu);
        Flavors.setUpRouteButton(requireContext(), menu);
        // Read on every build. Settings replaces the host screen, whose setSupportActionBar on return rebuilds this menu.
        if (Preferences.isUpnpEnabled()) {
            UpnpRouteSetup.pointAtUpnpRenderers(menu);
        } else if (Flavors.routeButtonIsOnlyForUpnp(requireContext())) {
            menu.findItem(R.id.media_route_menu_item).setVisible(false);
        }
    }

    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, ViewGroup container, Bundle savedInstanceState) {
        activity = (MainActivity) getActivity();

        bind = FragmentToolbarBinding.inflate(inflater, container, false);
        View view = bind.getRoot();

        libraryViewModel = new ViewModelProvider(requireActivity()).get(LibraryViewModel.class);
        mainViewModel = new ViewModelProvider(requireActivity()).get(MainViewModel.class);

        return view;
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);

        initMusicLibrarySwitcher();
        initOfflineChip();
    }

    @Override
    public void onResume() {
        super.onResume();
        // Catches a restore that put the pager back on Podcast or Radio.
        updateMusicLibraryIndicator();
    }

    @Override
    public void onDestroyView() {
        super.onDestroyView();
        chipStatus = null;
        bind = null;
    }

    @Override
    public boolean onOptionsItemSelected(@NonNull MenuItem item) {
        if (item.getItemId() == R.id.action_settings) {
            activity.navController.navigate(R.id.settingsFragment);
            return true;
        }

        return false;
    }

    private void initMusicLibrarySwitcher() {
        if (!isLibraryScopedScreen()) return;

        // The list is cached on the activity scoped LibraryViewModel, so once it has arrived the
        // Library tab and this share it. Until then either screen can be the one that fetches it.
        libraryViewModel.getMusicFolders(getViewLifecycleOwner()).observe(getViewLifecycleOwner(), folders -> {
            musicFolders.clear();
            if (folders != null) musicFolders.addAll(folders);
            // The toolbar is there from app start, so a stale choice is dropped here at the latest.
            MusicFolderChoice.reconcile(folders, () -> mainViewModel.setActiveMusicFolderId(null));
            updateMusicLibraryIndicator();
        });

        mainViewModel.getActiveMusicFolderId().observe(getViewLifecycleOwner(), musicFolderId -> updateMusicLibraryIndicator());

        // The server name (read in initOfflineChip, from the server table) updates the line too.
    }

    /**
     * The chip says the app is offline and opens the sheet that says why. It shows on every screen
     * with this toolbar (Home, Library, Downloads), Downloads included, since that is where music
     * still plays.
     */
    private void initOfflineChip() {
        // One listener for the title row on every screen: while offline the row is the chip's
        // large touch target, otherwise it opens the library menu where one applies. Whether it
        // takes taps at all is decided in updateMusicLibraryIndicator.
        bind.toolbarTitleContainer.setOnClickListener(this::onTitleRowClick);

        NetworkGraph.getOfflineMode().isOfflineLiveData().observe(getViewLifecycleOwner(), isOffline -> {
            offline = Boolean.TRUE.equals(isOffline);
            updateMusicLibraryIndicator();
        });

        // The server name comes from the server table: it names the chip and the library line.
        LiveData<String> serverNames = OfflineStatusChip.activeServerName();
        serverNames.observe(getViewLifecycleOwner(), name -> {
            serverName = name;
            updateMusicLibraryIndicator();
        });

        // The same component as the page headers: it follows the one process-wide debounced status
        // (OfflineChipFeed, shown after 1.5 s of continuous non-online status, hidden at once on
        // online; a new screen gets the current value immediately, so navigating during an outage
        // does not flicker), sets the text and opens the sheet. The toolbar keeps the visibility,
        // since the chip takes the place of the library line.
        OfflineStatusChip.bind(bind.toolbarOfflineChip.getRoot(), getViewLifecycleOwner(),
                requireActivity().getSupportFragmentManager(), serverNames, View.INVISIBLE, true, status -> {
                    boolean appeared = status != null && chipStatus == null;
                    chipStatus = status;
                    updateMusicLibraryIndicator();
                    // Scrolled away, the chip would never be seen: the app bar comes back when the status leaves Online.
                    if (appeared && bind != null) bind.getRoot().setExpanded(true, true);
                });
    }

    private void onTitleRowClick(View anchor) {
        // The chip opens the sheet, and so does the row while actually offline before the chip shows.
        if (chipStatus != null || offline) {
            showOfflineDetails();
        } else if (isLibraryScopedScreen()) {
            showMusicLibraryMenu(anchor);
        }
    }

    private void showOfflineDetails() {
        // Shown by the activity, so there is one sheet at a time whichever screen's toolbar opened it.
        OfflineStatusChip.showDetails(requireActivity().getSupportFragmentManager(), serverName);
    }

    /**
     * Home calls this when its pager changes page.
     */
    public void refreshMusicLibraryIndicator() {
        updateMusicLibraryIndicator();
    }

    /**
     * Podcasts and internet radio are no more library scoped than downloads are, and they are
     * pages of Home's pager, so the nav destination cannot tell them apart. Asked of Home on every
     * update instead of being pushed once.
     */
    private boolean isLibraryScopedTab() {
        Fragment parent = getParentFragment();
        return !(parent instanceof HomeFragment) || ((HomeFragment) parent).isLibraryScopedTab();
    }

    /**
     * Downloads are local files that no library filter reaches, so a line naming one there would
     * describe something other than what is on the screen.
     *
     * Asked of the host fragment, not the NavController: a dialog destination becomes the current
     * destination without destroying this view, so consulting the graph made Downloads answer yes
     * while a bottom sheet was open.
     */
    private boolean isLibraryScopedScreen() {
        return !(getParentFragment() instanceof DownloadFragment);
    }

    private void updateMusicLibraryIndicator() {
        if (bind == null) return;

        // While the chip shows (offline, or a server problem) it takes the place of the line: the
        // library cannot be changed without the server, and the filter in force comes back with
        // the line once online.
        OfflineStatusText.ChipText chip = chipStatus == null ? null : OfflineStatusText.INSTANCE.chip(chipStatus);
        if (chip != null) {
            // The chip's text and description are set by OfflineStatusChip.
            // The whole title row opens the offline sheet, a touch target far larger than the
            // 28 dp chip alone.
            bind.toolbarTitleContainer.setClickable(true);
            showStatus(bind.toolbarMusicLibraryTextView, bind.toolbarOfflineChip.getRoot(), false, true);
            return;
        }

        // One library offers no choice. A filter in force has to stay visible whatever the folder
        // list says, because this is the only way to clear one from outside Settings, and the list
        // is empty for as long as the server has not answered.
        boolean canChoose = musicFolders.size() > 1 || Preferences.getActiveMusicFolderId() != null;
        boolean visible = canChoose && isLibraryScopedScreen() && isLibraryScopedTab();

        // Podcast and Radio are the tabs the library never reaches, so the line carries the
        // server instead of nothing. No caret there, since nothing is tappable.
        boolean showServerName = !visible && serverName != null && isLibraryScopedScreen();

        // The library menu is disabled only while actually offline; before the chip shows, the row
        // still opens the sheet (onTitleRowClick).
        boolean menuEnabled = visible && !offline;
        bind.toolbarTitleContainer.setClickable(menuEnabled || offline);
        showStatus(bind.toolbarMusicLibraryTextView, bind.toolbarOfflineChip.getRoot(), visible || showServerName, false);
        bind.toolbarMusicLibraryTextView.setCompoundDrawablesRelativeWithIntrinsicBounds(
                0, 0, menuEnabled ? R.drawable.ic_expand_more_small : 0, 0);

        if (showServerName) {
            bind.toolbarMusicLibraryTextView.setText(serverName);
            return;
        }

        if (!visible) return;

        // Never the raw id: the list's name, else the one stored with the choice, else a generic text.
        String name = MusicFolderUtil.displayName(musicFolders, Preferences.getActiveMusicFolderId(),
                Preferences.getActiveMusicFolderName(), getString(R.string.settings_music_library_selected));
        bind.toolbarMusicLibraryTextView.setText(name != null ? name : getString(R.string.settings_music_library_all));
    }

    /**
     * Shows the library line, the offline chip or neither under the title. What is not shown is
     * INVISIBLE, never GONE, so the status line keeps the height of the taller of the two in every
     * state and the title, the icon and the tabs below the toolbar don't move when the app goes
     * offline or comes back (see fragment_toolbar.xml).
     */
    static void showStatus(View line, View chip, boolean showLine, boolean showChip) {
        line.setVisibility(showLine ? View.VISIBLE : View.INVISIBLE);
        chip.setVisibility(showChip ? View.VISIBLE : View.INVISIBLE);
    }

    private void showMusicLibraryMenu(View anchor) {
        PopupMenu popup = new PopupMenu(requireContext(), anchor);
        String activeMusicFolderId = Preferences.getActiveMusicFolderId();

        // Item ids are the folder's position in the list plus one, leaving zero for every library.
        // NO_CHECKED_ITEM means the stored library is not in the list, which happens when the
        // server dropped it or never answered. Checking every library there would say no filter is
        // running while the requests still carry one, so nothing is checked and the line above the
        // menu keeps naming the id that is actually in force.
        int checkedItemId = activeMusicFolderId == null ? ALL_LIBRARIES_ITEM_ID : NO_CHECKED_ITEM;
        popup.getMenu().add(MUSIC_LIBRARY_MENU_GROUP, ALL_LIBRARIES_ITEM_ID, ALL_LIBRARIES_ITEM_ID, R.string.settings_music_library_all);

        for (int i = 0; i < musicFolders.size(); i++) {
            MusicFolder musicFolder = musicFolders.get(i);
            if (musicFolder.getId() == null) continue;

            String name = musicFolder.getName() != null ? musicFolder.getName() : musicFolder.getId();
            popup.getMenu().add(MUSIC_LIBRARY_MENU_GROUP, i + 1, i + 1, name);

            if (musicFolder.getId().equals(activeMusicFolderId)) checkedItemId = i + 1;
        }

        // Checkable has to be granted to the group before an item will accept being checked.
        popup.getMenu().setGroupCheckable(MUSIC_LIBRARY_MENU_GROUP, true, true);
        if (checkedItemId != NO_CHECKED_ITEM) popup.getMenu().findItem(checkedItemId).setChecked(true);

        // Resolve the id while the menu is built. Reading it back by position on click would pick
        // whatever now sits at that index if a later fetch replaced the list.
        List<String> itemIds = new ArrayList<>();
        List<String> itemNames = new ArrayList<>();
        for (MusicFolder musicFolder : musicFolders) {
            itemIds.add(musicFolder.getId());
            itemNames.add(musicFolder.getName());
        }

        popup.setOnMenuItemClickListener(menuItem -> {
            int index = menuItem.getItemId() - 1;
            String selectedId = index < 0 ? Preferences.MUSIC_FOLDER_ALL : itemIds.get(index);

            // A null id never got a menu item, so reaching here with one is not possible today.
            if (selectedId == null) return true;

            mainViewModel.setActiveMusicFolderId(selectedId);
            // The name goes with the choice, so Settings can show it while the folder list cannot load.
            Preferences.setActiveMusicFolderName(index < 0 ? null : itemNames.get(index));
            return true;
        });

        popup.show();
    }
}
