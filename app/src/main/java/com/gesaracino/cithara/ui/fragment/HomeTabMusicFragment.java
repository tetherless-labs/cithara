package com.gesaracino.cithara.ui.fragment;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.net.ConnectivityManager;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.util.Log;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.PopupMenu;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.StringRes;
import androidx.core.view.ViewCompat;
import androidx.fragment.app.Fragment;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.Observer;
import androidx.lifecycle.ViewModelProvider;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.session.MediaBrowser;
import androidx.media3.session.SessionToken;
import androidx.navigation.Navigation;
import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import androidx.recyclerview.widget.PagerSnapHelper;
import androidx.recyclerview.widget.SnapHelper;
import androidx.viewpager2.widget.ViewPager2;

import kotlin.Pair;
import androidx.lifecycle.MutableLiveData;
import com.gesaracino.cithara.viewmodel.PullController;
import com.gesaracino.cithara.viewmodel.PullState;
import com.gesaracino.cithara.R;
import com.gesaracino.cithara.core.network.NetworkGraph;
import com.gesaracino.cithara.databinding.FragmentHomeTabMusicBinding;
import com.gesaracino.cithara.helper.recyclerview.CustomLinearSnapHelper;
import com.gesaracino.cithara.helper.recyclerview.DotsIndicatorDecoration;
import com.gesaracino.cithara.interfaces.ClickCallback;
import com.gesaracino.cithara.interfaces.ScrollToTop;
import com.gesaracino.cithara.library.server.SignedInAccount;
import com.gesaracino.cithara.model.HomeSector;
import com.gesaracino.cithara.repository.PlaylistRepository;
import com.gesaracino.cithara.service.DownloaderManager;
import com.gesaracino.cithara.service.MediaManager;
import com.gesaracino.cithara.service.MediaService;
import com.gesaracino.cithara.subsonic.models.AlbumID3;
import com.gesaracino.cithara.subsonic.models.ArtistID3;
import com.gesaracino.cithara.subsonic.models.Child;
import com.gesaracino.cithara.subsonic.models.Share;
import com.gesaracino.cithara.ui.activity.MainActivity;
import com.gesaracino.cithara.ui.feedback.ActionFeedback;
import com.gesaracino.cithara.ui.adapter.AlbumAdapter;
import com.gesaracino.cithara.ui.adapter.AlbumHorizontalAdapter;
import com.gesaracino.cithara.ui.adapter.ArtistAdapter;
import com.gesaracino.cithara.ui.adapter.ArtistHorizontalAdapter;
import com.gesaracino.cithara.ui.adapter.DiscoverSongAdapter;
import com.gesaracino.cithara.ui.adapter.ContinueListeningAdapter;
import com.gesaracino.cithara.ui.adapter.PlaylistHorizontalAdapter;
import com.gesaracino.cithara.ui.adapter.ShareHorizontalAdapter;
import com.gesaracino.cithara.ui.adapter.SimilarTrackAdapter;
import com.gesaracino.cithara.ui.adapter.SongHorizontalAdapter;
import com.gesaracino.cithara.ui.adapter.YearAdapter;
import com.gesaracino.cithara.ui.itemmenu.ServerActions;
import com.gesaracino.cithara.ui.section.ChoiceMenu;
import com.gesaracino.cithara.ui.section.MissingStarred;
import com.gesaracino.cithara.ui.section.SectionHeaders;
import com.gesaracino.cithara.ui.section.ListRetry;
import com.gesaracino.cithara.ui.section.SectionState;
import com.gesaracino.cithara.ui.section.SectionViews;
import com.gesaracino.cithara.ui.section.StarredDownloadRow;
import com.gesaracino.cithara.ui.dialog.HomeRearrangementDialog;
import com.gesaracino.cithara.util.Constants;
import com.gesaracino.cithara.util.DownloadUtil;
import com.gesaracino.cithara.util.ExternalAudioReader;
import com.gesaracino.cithara.util.MusicUtil;
import com.gesaracino.cithara.util.Preferences;
import com.gesaracino.cithara.util.StarredSync;
import com.gesaracino.cithara.util.StarredSyncOutcome;
import com.gesaracino.cithara.util.TileSizeManager;
import com.gesaracino.cithara.util.UIUtil;
import com.gesaracino.cithara.viewmodel.HomeViewModel;
import com.gesaracino.cithara.viewmodel.TopSongsSection;
import com.gesaracino.cithara.viewmodel.MainViewModel;
import com.gesaracino.cithara.viewmodel.MixStart;
import com.gesaracino.cithara.viewmodel.PlaybackViewModel;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.common.util.concurrent.ListenableFuture;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

@UnstableApi
public class HomeTabMusicFragment extends Fragment implements ClickCallback, ScrollToTop {
    private static final String TAG = "HomeFragment";

    private FragmentHomeTabMusicBinding bind;
    private MainActivity activity;
    private HomeViewModel homeViewModel;
    /** The sections this view set up, each with its views: what the pull's empty page is drawn over. */
    private final List<HomeSection> pageSections = new ArrayList<>();
    /** Whether the page itself says what happened to the pull; see {@link PullBinding}. */
    private final MutableLiveData<Boolean> pageSpeaks = new MutableLiveData<>();
    private MainViewModel mainViewModel;
    private PlaybackViewModel playbackViewModel;
    /** The period of "Your top songs": the label its button shows, ticked in the menu that changes it. The view model keeps the period, so a new view shows the one chosen. */
    @StringRes
    private int topSongsPeriod = R.string.home_top_songs_period_week;

    private DiscoverSongAdapter discoverSongAdapter;
    private SimilarTrackAdapter similarMusicAdapter;
    private ArtistAdapter bestOfArtistAdapter;
    private SongHorizontalAdapter starredSongAdapter;
    private SongHorizontalAdapter topSongAdapter;
    private AlbumHorizontalAdapter starredAlbumAdapter;
    private ArtistHorizontalAdapter starredArtistAdapter;
    private AlbumAdapter recentlyAddedAlbumAdapter;
    private AlbumAdapter recentlyPlayedAlbumAdapter;
    private AlbumAdapter mostPlayedAlbumAdapter;
    private AlbumHorizontalAdapter newReleasesAlbumAdapter;
    private YearAdapter yearAdapter;
    private PlaylistHorizontalAdapter playlistHorizontalAdapter;
    private ShareHorizontalAdapter shareHorizontalAdapter;

    private ListenableFuture<MediaBrowser> mediaBrowserListenableFuture;
    private ContinueListeningAdapter continueListeningAdapter;
    private Observer<List<Child>> bestOfObserver = null;

    // What is starred and not downloaded yet, by type (see initDownloadRow()).
    private int missingSongs = 0;
    private int missingAlbums = 0;
    private int missingArtists = 0;

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container, @Nullable Bundle savedInstanceState) {
        activity = (MainActivity) getActivity();

        bind = FragmentHomeTabMusicBinding.inflate(inflater, container, false);
        View view = bind.getRoot();
        homeViewModel = new ViewModelProvider(requireActivity()).get(HomeViewModel.class);
        mainViewModel = new ViewModelProvider(requireActivity()).get(MainViewModel.class);
        playbackViewModel = new ViewModelProvider(requireActivity()).get(PlaybackViewModel.class);

        init();

        return view;
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);

        initDownloadRow();
        initDiscoverSongSlideView();
        initContinueListening();
        initSimilarSongView();
        initArtistBestOf();
        initStarredTracksView();
        initStarredAlbumsView();
        initStarredArtistsView();
        initMostPlayedAlbumView();
        initRecentPlayedAlbumView();
        initNewReleasesView();
        initYearSongView();
        initRecentAddedAlbumView();
        initTopSongsView();
        initPinnedPlaylistsView();
        initSharesView();
        initHomeReorganizer();
        initMusicFolderChangeListener();
        initOfflineModeListener();
        initPull();

        reorder();
    }

    @Override
    public void onStart() {
        super.onStart();

        initializeMediaBrowser();

        if (continueListeningAdapter != null) {
            continueListeningAdapter.setMediaBrowserFuture(mediaBrowserListenableFuture);
        }

        MediaManager.registerPlaybackObserver(mediaBrowserListenableFuture, playbackViewModel);
        observeStarredSongsPlayback();
        observeTopSongsPlayback();
    }

    @Override
    public void onResume() {
        super.onResume();
        refreshSharesView();
        refreshPlaylistView();
        if (topSongAdapter != null) setTopSongsMediaBrowserListenableFuture();
        if (starredSongAdapter != null) setStarredSongsMediaBrowserListenableFuture();
    }

    @Override
    public void onStop() {
        releaseMediaBrowser();
        super.onStop();
    }

    @Override
    public void onDestroyView() {
        super.onDestroyView();
        pageSections.clear();
        bind = null;
    }

    private void init() {
        bind.discoveryTextViewClickable.setOnClickListener(v -> {
            // Songs from the server only: offline it says so at once and sends nothing; a failure says why.
            ServerActions.withServerSongs(activity, null, homeViewModel::getRandomShuffleSample, loaded -> {
                if (bind == null) return;
                List<Child> songs = new ArrayList<>(loaded);
                MusicUtil.ratingFilter(songs);

                if (!songs.isEmpty()) {
                    MediaManager.startQueue(mediaBrowserListenableFuture, songs, 0);
                    activity.setBottomSheetInPeek(true);
                }
            });
        });

        bind.starredTracksTextViewClickable.setOnClickListener(v -> {
            Bundle bundle = new Bundle();
            bundle.putString(Constants.MEDIA_STARRED, Constants.MEDIA_STARRED);
            activity.navController.navigate(R.id.action_homeFragment_to_songListPageFragment, bundle);
        });

        bind.starredAlbumsTextViewClickable.setOnClickListener(v -> {
            Bundle bundle = new Bundle();
            bundle.putString(Constants.ALBUM_STARRED, Constants.ALBUM_STARRED);
            activity.navController.navigate(R.id.action_homeFragment_to_albumListPageFragment, bundle);
        });

        bind.starredArtistsTextViewClickable.setOnClickListener(v -> {
            Bundle bundle = new Bundle();
            bundle.putString(Constants.ARTIST_STARRED, Constants.ARTIST_STARRED);
            activity.navController.navigate(R.id.action_homeFragment_to_artistListPageFragment, bundle);
        });

        bind.recentlyAddedAlbumsTextViewClickable.setOnClickListener(v -> {
            Bundle bundle = new Bundle();
            bundle.putString(Constants.ALBUM_RECENTLY_ADDED, Constants.ALBUM_RECENTLY_ADDED);
            activity.navController.navigate(R.id.action_homeFragment_to_albumListPageFragment, bundle);
        });

        bind.playlistCatalogueTextViewClickable.setOnClickListener(v -> {
            Bundle bundle = new Bundle();
            bundle.putString(Constants.PLAYLIST_ALL, Constants.PLAYLIST_ALL);
            activity.navController.navigate(R.id.action_homeFragment_to_playlistCatalogueFragment, bundle);
        });

        bind.recentlyPlayedAlbumsTextViewClickable.setOnClickListener(v -> {
            Bundle bundle = new Bundle();
            bundle.putString(Constants.ALBUM_RECENTLY_PLAYED, Constants.ALBUM_RECENTLY_PLAYED);
            activity.navController.navigate(R.id.action_homeFragment_to_albumListPageFragment, bundle);
        });

        bind.mostPlayedAlbumsTextViewClickable.setOnClickListener(v -> {
            Bundle bundle = new Bundle();
            bundle.putString(Constants.ALBUM_MOST_PLAYED, Constants.ALBUM_MOST_PLAYED);
            activity.navController.navigate(R.id.action_homeFragment_to_albumListPageFragment, bundle);
        });

        bind.topSongsPeriodButton.setOnClickListener(view -> showPopupMenu(view, R.menu.filter_top_songs_popup_menu));
        setTopSongsPeriod(topSongsPeriodLabel(homeViewModel.getTopSongsPeriod().getValue()));

        // The see all buttons have no text: each is named after its section.
        SectionHeaders.labelSeeAll(bind.starredTracksTextViewClickable, bind.starredTracksTitleTextView);
        SectionHeaders.labelSeeAll(bind.starredAlbumsTextViewClickable, bind.starredAlbumsTitleTextView);
        SectionHeaders.labelSeeAll(bind.starredArtistsTextViewClickable, bind.starredArtistsTitleTextView);
        SectionHeaders.labelSeeAll(bind.recentlyAddedAlbumsTextViewClickable, bind.recentlyAddedAlbumsTitleTextView);
        SectionHeaders.labelSeeAll(bind.recentlyPlayedAlbumsTextViewClickable, bind.recentlyPlayedAlbumsTitleTextView);
        SectionHeaders.labelSeeAll(bind.mostPlayedAlbumsTextViewClickable, bind.mostPlayedAlbumsTitleTextView);
        SectionHeaders.labelSeeAll(bind.playlistCatalogueTextViewClickable, bind.pinnedPlaylistsTextView);
    }

    /**
     * One row for the starred songs, albums and artists that are not downloaded yet, shown when the
     * sync of any of the three is on and something of it is missing. The counting is the one the three
     * cards it replaces did.
     */
    private void initDownloadRow() {
        initMissingSongs();
        initMissingAlbums();
        initMissingArtists();

        bind.homeDownloadRowButton.setOnClickListener(v -> onDownloadRowClick());
        bind.homeDownloadRowDismiss.setOnClickListener(v -> {
            StarredDownloadRow.dismiss(currentMissing());
            updateDownloadRow();
        });
    }

    private MissingStarred currentMissing() {
        return new MissingStarred(missingSongs, missingAlbums, missingArtists);
    }

    private void updateDownloadRow() {
        if (bind == null) return;

        MissingStarred missing = currentMissing();
        boolean show = missing.getTotal() > 0 && !StarredDownloadRow.isDismissed(missing);
        if (show) bind.homeDownloadRowText.setText(missing.describe(getResources()));

        int visibility = show ? View.VISIBLE : View.GONE;
        if (bind.homeDownloadRow.getVisibility() != visibility) {
            bind.homeDownloadRow.setVisibility(visibility);
            reorder();
        }
    }

    private void onDownloadRowClick() {
        MissingStarred missing = currentMissing();
        if (missing.getTotal() == 0) return;

        // With no network it cannot be mobile data: the songs are queued, and the download says they wait.
        // With "Download only on Wi-Fi" on, nothing is downloaded over mobile data either: the songs wait for
        // Wi-Fi, and the message after the tap says so, so asking about mobile data would be wrong.
        if (NetworkGraph.isDeviceConnected() && isActiveNetworkMetered() && !Preferences.isDownloadWifiOnly()) {
            new MaterialAlertDialogBuilder(requireContext())
                    .setTitle(R.string.home_download_mobile_title)
                    .setMessage(getString(R.string.home_download_mobile_message, missing.describeCounts(getResources())))
                    .setPositiveButton(R.string.home_sync_starred_download, (dialog, which) -> startDownload(missing))
                    .setNegativeButton(android.R.string.cancel, null)
                    .show();
        } else {
            startDownload(missing);
        }
    }

    private boolean isActiveNetworkMetered() {
        ConnectivityManager connectivityManager = (ConnectivityManager) requireContext().getSystemService(Context.CONNECTIVITY_SERVICE);
        return connectivityManager != null && connectivityManager.isActiveNetworkMetered();
    }

    /** What the three Download buttons of the old cards ran, for each type that has something missing. */
    private void startDownload(MissingStarred missing) {
        if (com.gesaracino.cithara.util.LockedPrompt.downloadBlocked()) return;
        Context context = requireContext().getApplicationContext();
        // Downloaded, so the row goes (and comes back only if more turns up missing). When the songs
        // could not be loaded, StarredSync says so and the row stays for another try.
        java.util.function.IntConsumer onResult = queued -> {
            if (!StarredSyncOutcome.putRowAway(queued)) return;
            StarredDownloadRow.dismiss(missing);
            if (bind != null) updateDownloadRow();
        };
        if (missing.getSongs() > 0) StarredSync.syncSongs(context, onResult);
        if (missing.getAlbums() > 0) StarredSync.syncAlbums(context, onResult);
        if (missing.getArtists() > 0) StarredSync.syncArtists(context, onResult);
    }

    private void initMissingSongs() {
        if (!Preferences.isStarredSyncEnabled()) return;

        homeViewModel.getAllStarredTracks().observe(getViewLifecycleOwner(), songs -> {
            if (songs == null) return;

            int songsToSyncCount = 0;
            if (Preferences.getDownloadDirectoryUri() == null) {
                DownloaderManager manager = DownloadUtil.getDownloadTracker(requireContext());
                for (Child song : songs) {
                    if (!manager.isDownloaded(song.getId())) songsToSyncCount++;
                }
            } else {
                for (Child song : songs) {
                    if (ExternalAudioReader.getUri(song) == null) songsToSyncCount++;
                }
            }

            missingSongs = songsToSyncCount;
            updateDownloadRow();
        });
    }

    private void initMissingAlbums() {
        if (!Preferences.isStarredAlbumsSyncEnabled()) return;

        homeViewModel.getStarredAlbums(getViewLifecycleOwner()).observe(getViewLifecycleOwner(), albums -> {
            if (albums == null) return;

            if (albums.isEmpty()) {
                missingAlbums = 0;
                updateDownloadRow();
            } else {
                checkIfAlbumsNeedSync(albums);
            }
        });
    }

    private void checkIfAlbumsNeedSync(List<AlbumID3> albums) {
        homeViewModel.getAllStarredAlbumSongs().observe(getViewLifecycleOwner(), allSongs -> {
            if (allSongs == null) return;

            int albumsNeedingSync = 0;
            boolean external = Preferences.getDownloadDirectoryUri() != null;
            DownloaderManager manager = external ? null : DownloadUtil.getDownloadTracker(requireContext());

            for (AlbumID3 album : albums) {
                for (Child song : allSongs) {
                    if (song.getAlbumId() != null && song.getAlbumId().equals(album.getId())
                            && (external ? ExternalAudioReader.getUri(song) == null : !manager.isDownloaded(song.getId()))) {
                        albumsNeedingSync++;
                        break;
                    }
                }
            }

            missingAlbums = albumsNeedingSync;
            updateDownloadRow();
        });
    }

    private void initMissingArtists() {
        if (!Preferences.isStarredArtistsSyncEnabled()) return;

        homeViewModel.getStarredArtists(getViewLifecycleOwner()).observe(getViewLifecycleOwner(), artists -> {
            if (artists == null) return;

            if (artists.isEmpty()) {
                missingArtists = 0;
                updateDownloadRow();
            } else {
                checkIfArtistsNeedSync(artists);
            }
        });
    }

    private void checkIfArtistsNeedSync(List<ArtistID3> artists) {
        homeViewModel.getAllStarredArtistSongs().observe(getViewLifecycleOwner(), allSongs -> {
            if (allSongs == null) return;

            int artistsNeedingSync = 0;
            boolean external = Preferences.getDownloadDirectoryUri() != null;
            DownloaderManager manager = external ? null : DownloadUtil.getDownloadTracker(requireContext());

            for (ArtistID3 artist : artists) {
                for (Child song : allSongs) {
                    if (song.getArtistId() != null && song.getArtistId().equals(artist.getId())
                            && (external ? ExternalAudioReader.getUri(song) == null : !manager.isDownloaded(song.getId()))) {
                        artistsNeedingSync++;
                        break;
                    }
                }
            }

            missingArtists = artistsNeedingSync;
            updateDownloadRow();
        });
    }

    private void initDiscoverSongSlideView() {
        if (!homeViewModel.isHomeSectorEnabled(Constants.HOME_SECTOR_DISCOVERY)) return;

        bind.discoverSongRecyclerView.setLayoutManager(new LinearLayoutManager(requireContext(), LinearLayoutManager.HORIZONTAL, false));
        bind.discoverSongRecyclerView.setHasFixedSize(true);

        discoverSongAdapter = new DiscoverSongAdapter(this);
        bind.discoverSongRecyclerView.setAdapter(discoverSongAdapter);

        // The data is observed before the state: the rating filter below changes the list in
        // place, and the state must see the filtered list.
        homeViewModel.getDiscoverSongSample(getViewLifecycleOwner()).observe(getViewLifecycleOwner(), songs -> {
            MusicUtil.ratingFilter(songs);

            if (songs != null) discoverSongAdapter.setItems(songs);
        });
        observeSectionState(homeViewModel.getDiscoverState(), bind.homeDiscoverSector, bind.discoverSongRecyclerView, bind.discoverNotice);
    }

    private void initContinueListening() {
        if (!homeViewModel.isHomeSectorEnabled(Constants.HOME_SECTOR_CONTINUE_LISTENING)) return;

        bind.continueListeningRecyclerView.setLayoutManager(new LinearLayoutManager(requireContext(), LinearLayoutManager.HORIZONTAL, false));
        bind.continueListeningRecyclerView.setHasFixedSize(true);

        continueListeningAdapter = new ContinueListeningAdapter(mediaBrowserListenableFuture);
        bind.continueListeningRecyclerView.setAdapter(continueListeningAdapter);

        // Read from the device, so it cannot fail: nothing saved is "answered, nothing there".
        homeViewModel.getContinueListening().observe(getViewLifecycleOwner(), resumePoints -> {
            if (resumePoints != null) continueListeningAdapter.setItems(resumePoints);
        });
        observeSectionState(homeViewModel.getContinueListeningState(), bind.homeContinueListeningSector, bind.continueListeningRecyclerView, bind.continueListeningNotice);
        homeViewModel.reloadContinueListening();

        syncBookmarks(false);
    }

    /**
     * Syncs the server bookmarks (async) so cross-device resume points appear too, then refreshes
     * Continue listening. The bookmark synchronizer applies the freshness window and the offline rule;
     * {@code force} only asks it to ignore the window.
     */
    private void syncBookmarks(boolean force) {
        homeViewModel.syncBookmarks(force, () -> {
            if (continueListeningAdapter == null || bind == null) return;
            homeViewModel.reloadContinueListening();
        });
    }

    private void initSimilarSongView() {
        if (!homeViewModel.isHomeSectorEnabled(Constants.HOME_SECTOR_MADE_FOR_YOU)) return;

        bind.similarTracksRecyclerView.setLayoutManager(new LinearLayoutManager(requireContext(), LinearLayoutManager.HORIZONTAL, false));
        bind.similarTracksRecyclerView.setHasFixedSize(true);

        similarMusicAdapter = new SimilarTrackAdapter(this);
        bind.similarTracksRecyclerView.setAdapter(similarMusicAdapter);
        // The data is observed before the state: the rating filter below changes the list in
        // place, and the state must see the filtered list.
        homeViewModel.getStarredTracksSample(getViewLifecycleOwner()).observe(getViewLifecycleOwner(), songs -> {
            MusicUtil.ratingFilter(songs);

            if (songs != null) similarMusicAdapter.setItems(songs);
        });
        observeSectionState(homeViewModel.getSimilarTracksState(), bind.homeSimilarTracksSector, bind.similarTracksRecyclerView, bind.similarTracksNotice);

        CustomLinearSnapHelper similarSongSnapHelper = new CustomLinearSnapHelper();
        similarSongSnapHelper.attachToRecyclerView(bind.similarTracksRecyclerView);
    }

    private void initArtistBestOf() {
        if (!homeViewModel.isHomeSectorEnabled(Constants.HOME_SECTOR_BEST_OF)) return;

        bind.bestOfArtistRecyclerView.setLayoutManager(new LinearLayoutManager(requireContext(), LinearLayoutManager.HORIZONTAL, false));
        bind.bestOfArtistRecyclerView.setHasFixedSize(true);

        bestOfArtistAdapter = new ArtistAdapter(this, true);
        bind.bestOfArtistRecyclerView.setAdapter(bestOfArtistAdapter);
        homeViewModel.getBestOfArtists(getViewLifecycleOwner()).observe(getViewLifecycleOwner(), artists -> {
            if (artists != null) bestOfArtistAdapter.setItems(artists);
        });
        observeSectionState(homeViewModel.getBestOfArtistsState(), bind.homeBestOfArtistSector, bind.bestOfArtistRecyclerView, bind.bestOfArtistNotice);

        CustomLinearSnapHelper artistBestOfSnapHelper = new CustomLinearSnapHelper();
        artistBestOfSnapHelper.attachToRecyclerView(bind.bestOfArtistRecyclerView);
    }

    private void initTopSongsView() {
        if (!homeViewModel.isHomeSectorEnabled(Constants.HOME_SECTOR_TOP_SONGS)) return;

        // Not setHasFixedSize(true): this recycler wraps its content and SongHorizontalAdapter updates
        // through a DiffUtil list, which does not ask the recycler to measure again. A recycler
        // measured while still empty (the view is created with the data already available) would
        // stay at the height of its padding, with the items clipped.

        topSongAdapter = new SongHorizontalAdapter(getViewLifecycleOwner(), this, true, false, null);
        bind.topSongsRecyclerView.setAdapter(topSongAdapter);
        setTopSongsMediaBrowserListenableFuture();
        reapplyTopSongsPlayback();
        // The play history is read from the device, so it cannot fail.
        // One observer for the life of the view: the view model follows the chosen period (and the
        // play history) behind this list, so the menu only sets the period.
        homeViewModel.getChronologySample(getViewLifecycleOwner()).observe(getViewLifecycleOwner(), chronologies -> {
            if (chronologies != null) {
                // An empty period keeps the layout it had; the section says "No content" over it.
                if (bind != null && !chronologies.isEmpty())
                    setRowSpanCount(bind.topSongsRecyclerView, chronologies.size(), 5);

                List<Child> topSongs = chronologies.stream()
                        .map(cronologia -> (Child) cronologia)
                        .collect(Collectors.toList());

                topSongAdapter.setItems(topSongs);
                reapplyTopSongsPlayback();
            }
        });
        observeSectionState(homeViewModel.getTopSongsState(), bind.homeGridTracksSector, bind.topSongsRecyclerView, bind.topSongsNotice);

        SnapHelper topTrackSnapHelper = new PagerSnapHelper();
        topTrackSnapHelper.attachToRecyclerView(bind.topSongsRecyclerView);

        bind.topSongsRecyclerView.addItemDecoration(
                new DotsIndicatorDecoration(
                        getResources().getDimensionPixelSize(R.dimen.radius),
                        getResources().getDimensionPixelSize(R.dimen.radius) * 4,
                        getResources().getDimensionPixelSize(R.dimen.dots_height),
                        requireContext().getResources().getColor(R.color.titleTextColor, null),
                        requireContext().getResources().getColor(R.color.titleTextColor, null))
        );
    }

    private void initStarredTracksView() {
        if (!homeViewModel.isHomeSectorEnabled(Constants.HOME_SECTOR_STARRED_TRACKS)) return;

        // No setHasFixedSize(true), for the reason given in initTopSongsView().

        starredSongAdapter = new SongHorizontalAdapter(getViewLifecycleOwner(), this, true, false, null);
        bind.starredTracksRecyclerView.setAdapter(starredSongAdapter);
        setStarredSongsMediaBrowserListenableFuture();
        reapplyStarredSongsPlayback();
        homeViewModel.getStarredTracks(getViewLifecycleOwner()).observe(getViewLifecycleOwner(), songs -> {
            if (songs != null) {
                if (bind != null)
                    setRowSpanCount(bind.starredTracksRecyclerView, songs.size(), 5);

                starredSongAdapter.setItems(songs);
                reapplyStarredSongsPlayback();
            }
        });
        observeSectionState(homeViewModel.getStarredTracksState(), bind.starredTracksSector, bind.starredTracksRecyclerView, bind.starredTracksNotice);

        SnapHelper starredTrackSnapHelper = new PagerSnapHelper();
        starredTrackSnapHelper.attachToRecyclerView(bind.starredTracksRecyclerView);

        bind.starredTracksRecyclerView.addItemDecoration(
                new DotsIndicatorDecoration(
                        getResources().getDimensionPixelSize(R.dimen.radius),
                        getResources().getDimensionPixelSize(R.dimen.radius) * 4,
                        getResources().getDimensionPixelSize(R.dimen.dots_height),
                        requireContext().getResources().getColor(R.color.titleTextColor, null),
                        requireContext().getResources().getColor(R.color.titleTextColor, null))
        );
    }

    private void initStarredAlbumsView() {
        if (!homeViewModel.isHomeSectorEnabled(Constants.HOME_SECTOR_STARRED_ALBUMS)) return;

        bind.starredAlbumsRecyclerView.setHasFixedSize(true);

        starredAlbumAdapter = new AlbumHorizontalAdapter(this);
        bind.starredAlbumsRecyclerView.setAdapter(starredAlbumAdapter);
        homeViewModel.getStarredAlbums(getViewLifecycleOwner()).observe(getViewLifecycleOwner(), albums -> {
            if (albums != null) {
                if (bind != null)
                    setRowSpanCount(bind.starredAlbumsRecyclerView, albums.size(), 5);

                starredAlbumAdapter.setItems(albums);
            }
        });
        observeSectionState(homeViewModel.getStarredAlbumsState(), bind.starredAlbumsSector, bind.starredAlbumsRecyclerView, bind.starredAlbumsNotice);

        SnapHelper starredAlbumSnapHelper = new PagerSnapHelper();
        starredAlbumSnapHelper.attachToRecyclerView(bind.starredAlbumsRecyclerView);

        bind.starredAlbumsRecyclerView.addItemDecoration(
                new DotsIndicatorDecoration(
                        getResources().getDimensionPixelSize(R.dimen.radius),
                        getResources().getDimensionPixelSize(R.dimen.radius) * 4,
                        getResources().getDimensionPixelSize(R.dimen.dots_height),
                        requireContext().getResources().getColor(R.color.titleTextColor, null),
                        requireContext().getResources().getColor(R.color.titleTextColor, null))
        );
    }

    private void initStarredArtistsView() {
        if (!homeViewModel.isHomeSectorEnabled(Constants.HOME_SECTOR_STARRED_ARTISTS)) return;

        bind.starredArtistsRecyclerView.setHasFixedSize(true);

        starredArtistAdapter = new ArtistHorizontalAdapter(this);
        bind.starredArtistsRecyclerView.setAdapter(starredArtistAdapter);
        homeViewModel.getStarredArtists(getViewLifecycleOwner()).observe(getViewLifecycleOwner(), artists -> {
            if (artists != null) {
                if (bind != null)
                    setRowSpanCount(bind.starredArtistsRecyclerView, artists.size(), 5);

                starredArtistAdapter.setItems(artists);
            }
        });
        observeSectionState(homeViewModel.getStarredArtistsState(), bind.starredArtistsSector, bind.starredArtistsRecyclerView, bind.starredArtistsNotice);

        SnapHelper starredArtistSnapHelper = new PagerSnapHelper();
        starredArtistSnapHelper.attachToRecyclerView(bind.starredArtistsRecyclerView);

        bind.starredArtistsRecyclerView.addItemDecoration(
                new DotsIndicatorDecoration(
                        getResources().getDimensionPixelSize(R.dimen.radius),
                        getResources().getDimensionPixelSize(R.dimen.radius) * 4,
                        getResources().getDimensionPixelSize(R.dimen.dots_height),
                        requireContext().getResources().getColor(R.color.titleTextColor, null),
                        requireContext().getResources().getColor(R.color.titleTextColor, null))
        );
    }

    private void initNewReleasesView() {
        if (!homeViewModel.isHomeSectorEnabled(Constants.HOME_SECTOR_NEW_RELEASES)) return;

        bind.newReleasesRecyclerView.setHasFixedSize(true);

        newReleasesAlbumAdapter = new AlbumHorizontalAdapter(this);
        bind.newReleasesRecyclerView.setAdapter(newReleasesAlbumAdapter);
        homeViewModel.getRecentlyReleasedAlbums(getViewLifecycleOwner()).observe(getViewLifecycleOwner(), albums -> {
            if (albums != null) {
                if (bind != null)
                    setRowSpanCount(bind.newReleasesRecyclerView, albums.size(), 5);

                newReleasesAlbumAdapter.setItems(albums);
            }
        });
        observeSectionState(homeViewModel.getNewReleasesState(), bind.homeNewReleasesSector, bind.newReleasesRecyclerView, bind.newReleasesNotice);

        SnapHelper newReleasesSnapHelper = new PagerSnapHelper();
        newReleasesSnapHelper.attachToRecyclerView(bind.newReleasesRecyclerView);

        bind.newReleasesRecyclerView.addItemDecoration(
                new DotsIndicatorDecoration(
                        getResources().getDimensionPixelSize(R.dimen.radius),
                        getResources().getDimensionPixelSize(R.dimen.radius) * 4,
                        getResources().getDimensionPixelSize(R.dimen.dots_height),
                        requireContext().getResources().getColor(R.color.titleTextColor, null),
                        requireContext().getResources().getColor(R.color.titleTextColor, null))
        );
    }

    private void initYearSongView() {
        if (!homeViewModel.isHomeSectorEnabled(Constants.HOME_SECTOR_FLASHBACK)) return;

        bind.yearsRecyclerView.setLayoutManager(new LinearLayoutManager(requireContext(), LinearLayoutManager.HORIZONTAL, false));
        bind.yearsRecyclerView.setHasFixedSize(true);

        yearAdapter = new YearAdapter(this);
        bind.yearsRecyclerView.setAdapter(yearAdapter);
        homeViewModel.getYearList(getViewLifecycleOwner()).observe(getViewLifecycleOwner(), years -> {
            if (years != null) yearAdapter.setItems(years);
        });
        observeSectionState(homeViewModel.getFlashbackState(), bind.homeFlashbackSector, bind.yearsRecyclerView, bind.flashbackNotice);

        CustomLinearSnapHelper yearSnapHelper = new CustomLinearSnapHelper();
        yearSnapHelper.attachToRecyclerView(bind.yearsRecyclerView);
    }

    private void initMostPlayedAlbumView() {
        if (!homeViewModel.isHomeSectorEnabled(Constants.HOME_SECTOR_MOST_PLAYED)) return;

        bind.mostPlayedAlbumsRecyclerView.setLayoutManager(new LinearLayoutManager(requireContext(), LinearLayoutManager.HORIZONTAL, false));
        bind.mostPlayedAlbumsRecyclerView.setHasFixedSize(true);

        mostPlayedAlbumAdapter = new AlbumAdapter(this);
        bind.mostPlayedAlbumsRecyclerView.setAdapter(mostPlayedAlbumAdapter);
        homeViewModel.getMostPlayedAlbums(getViewLifecycleOwner()).observe(getViewLifecycleOwner(), albums -> {
            if (albums != null) mostPlayedAlbumAdapter.setItems(albums);
        });
        observeSectionState(homeViewModel.getMostPlayedAlbumsState(), bind.homeMostPlayedAlbumsSector, bind.mostPlayedAlbumsRecyclerView, bind.mostPlayedAlbumsNotice);

        CustomLinearSnapHelper mostPlayedAlbumSnapHelper = new CustomLinearSnapHelper();
        mostPlayedAlbumSnapHelper.attachToRecyclerView(bind.mostPlayedAlbumsRecyclerView);
    }

    private void initRecentPlayedAlbumView() {
        if (!homeViewModel.isHomeSectorEnabled(Constants.HOME_SECTOR_LAST_PLAYED)) return;

        bind.recentlyPlayedAlbumsRecyclerView.setLayoutManager(new LinearLayoutManager(requireContext(), LinearLayoutManager.HORIZONTAL, false));
        bind.recentlyPlayedAlbumsRecyclerView.setHasFixedSize(true);

        recentlyPlayedAlbumAdapter = new AlbumAdapter(this);
        bind.recentlyPlayedAlbumsRecyclerView.setAdapter(recentlyPlayedAlbumAdapter);
        homeViewModel.getRecentlyPlayedAlbumList(getViewLifecycleOwner()).observe(getViewLifecycleOwner(), albums -> {
            if (albums != null) recentlyPlayedAlbumAdapter.setItems(albums);
        });
        observeSectionState(homeViewModel.getRecentlyPlayedAlbumsState(), bind.homeRecentlyPlayedAlbumsSector, bind.recentlyPlayedAlbumsRecyclerView, bind.recentlyPlayedAlbumsNotice);

        CustomLinearSnapHelper recentPlayedAlbumSnapHelper = new CustomLinearSnapHelper();
        recentPlayedAlbumSnapHelper.attachToRecyclerView(bind.recentlyPlayedAlbumsRecyclerView);
    }

    private void initRecentAddedAlbumView() {
        if (!homeViewModel.isHomeSectorEnabled(Constants.HOME_SECTOR_RECENTLY_ADDED)) return;

        bind.recentlyAddedAlbumsRecyclerView.setLayoutManager(new LinearLayoutManager(requireContext(), LinearLayoutManager.HORIZONTAL, false));
        bind.recentlyAddedAlbumsRecyclerView.setHasFixedSize(true);

        recentlyAddedAlbumAdapter = new AlbumAdapter(this);
        bind.recentlyAddedAlbumsRecyclerView.setAdapter(recentlyAddedAlbumAdapter);
        homeViewModel.getMostRecentlyAddedAlbums(getViewLifecycleOwner()).observe(getViewLifecycleOwner(), albums -> {
            if (albums != null) recentlyAddedAlbumAdapter.setItems(albums);
        });
        observeSectionState(homeViewModel.getRecentlyAddedAlbumsState(), bind.homeRecentlyAddedAlbumsSector, bind.recentlyAddedAlbumsRecyclerView, bind.recentlyAddedAlbumsNotice);

        CustomLinearSnapHelper recentAddedAlbumSnapHelper = new CustomLinearSnapHelper();
        recentAddedAlbumSnapHelper.attachToRecyclerView(bind.recentlyAddedAlbumsRecyclerView);
    }

    /**
     * A grid row gets its layout manager once; a new list only changes the span count, so the row
     * keeps the position the user scrolled it to.
     */
    private void setRowSpanCount(RecyclerView row, int itemCount, int maxSpan) {
        int span = UIUtil.getSpanCount(itemCount, maxSpan);
        RecyclerView.LayoutManager manager = row.getLayoutManager();
        if (manager instanceof GridLayoutManager) {
            GridLayoutManager grid = (GridLayoutManager) manager;
            if (grid.getSpanCount() != span) grid.setSpanCount(span);
        } else {
            row.setLayoutManager(new GridLayoutManager(requireContext(), span, GridLayoutManager.HORIZONTAL, false));
        }
    }

    private void initPinnedPlaylistsView() {
        if (!homeViewModel.isHomeSectorEnabled(Constants.HOME_SECTOR_PINNED_PLAYLISTS)) return;

        bind.pinnedPlaylistsRecyclerView.setHasFixedSize(true);

        playlistHorizontalAdapter = new PlaylistHorizontalAdapter(this);
        bind.pinnedPlaylistsRecyclerView.setAdapter(playlistHorizontalAdapter);
        // The shared catalogue shows saved playlists while it revalidates,
        // and the row's state says what the answer was.
        homeViewModel.getPinnedPlaylists(getViewLifecycleOwner()).observe(getViewLifecycleOwner(), playlists -> {
            if (playlists != null) {
                if (bind != null)
                    setRowSpanCount(bind.pinnedPlaylistsRecyclerView, playlists.size(), 5);

                playlistHorizontalAdapter.setItems(playlists);
            }
        });
        observeSectionState(homeViewModel.getPinnedPlaylistsState(), bind.pinnedPlaylistsSector, bind.pinnedPlaylistsRecyclerView, bind.pinnedPlaylistsNotice);

        SnapHelper pinnedPlaylistsSnapHelper = new PagerSnapHelper();
        pinnedPlaylistsSnapHelper.attachToRecyclerView(bind.pinnedPlaylistsRecyclerView);

        bind.pinnedPlaylistsRecyclerView.addItemDecoration(
                new DotsIndicatorDecoration(
                        getResources().getDimensionPixelSize(R.dimen.radius),
                        getResources().getDimensionPixelSize(R.dimen.radius) * 4,
                        getResources().getDimensionPixelSize(R.dimen.dots_height),
                        requireContext().getResources().getColor(R.color.titleTextColor, null),
                        requireContext().getResources().getColor(R.color.titleTextColor, null))
        );
    }

    private void initSharesView() {
        if (!homeViewModel.isHomeSectorEnabled(Constants.HOME_SECTOR_SHARED)) return;

        bind.sharesRecyclerView.setHasFixedSize(true);

        shareHorizontalAdapter = new ShareHorizontalAdapter(this);
        bind.sharesRecyclerView.setAdapter(shareHorizontalAdapter);
        if (Preferences.isSharingEnabled()) {
            homeViewModel.getShares(getViewLifecycleOwner()).observe(getViewLifecycleOwner(), shares -> {
                if (shares != null) {
                    if (bind != null)
                        setRowSpanCount(bind.sharesRecyclerView, shares.size(), 10);

                    shareHorizontalAdapter.setItems(shares);
                }
            });
            // With sharing off in the settings the section is not shown at all, so no state.
            observeSectionState(homeViewModel.getSharesState(), bind.sharesSector, bind.sharesRecyclerView, bind.sharesNotice);
            homeViewModel.getSharesAnsweredWithoutList().observe(getViewLifecycleOwner(), noList -> showSections());
            ListRetry.onTap(bind.sharesRetry, R.string.home_title_shares,
                    () -> homeViewModel.retryShares(getViewLifecycleOwner()));
            final java.util.Set<String> requestedShareEdits = new java.util.HashSet<>();
            com.gesaracino.cithara.library.shares.ShareRevocationBridge.pendingEdits().observe(getViewLifecycleOwner(), edits -> {
                if (bind == null) return;
                shareHorizontalAdapter.setPendingEdits(edits);
                if (edits == null) {
                    requestedShareEdits.clear();
                    homeViewModel.setConfirmedShareEdits(null);
                    return;
                }
                java.util.List<com.gesaracino.cithara.library.shares.PendingShareEdit> confirmed = new java.util.ArrayList<>();
                boolean needsRefresh = false;
                for (com.gesaracino.cithara.library.shares.PendingShareEdit edit : edits) {
                    if ("confirmed".equals(edit.getState()) || "confirmed-partial".equals(edit.getState()) || "absent".equals(edit.getState())) {
                        confirmed.add(edit);
                        if (requestedShareEdits.add(edit.getRevision())) needsRefresh = true;
                    }
                }
                homeViewModel.setConfirmedShareEdits(confirmed);
                if (needsRefresh) homeViewModel.refreshSharesAfterWrite(getViewLifecycleOwner());
            });
            final boolean[] hadPending = {false};
            com.gesaracino.cithara.library.shares.ShareRevocationBridge.pending().observe(getViewLifecycleOwner(), pending -> {
                if (bind == null) return;
                if (pending == null) {
                    shareHorizontalAdapter.setPendingUnavailable();
                    bind.sharesRevocationPending.setVisibility(View.GONE);
                    return;
                }
                shareHorizontalAdapter.setPending(pending);
                boolean hasPending = false;
                boolean refused = false;
                boolean signIn = false;
                for (com.gesaracino.cithara.library.shares.PendingRevocation row : pending) {
                    if (!"confirmed".equals(row.getState())) hasPending = true;
                    if ("refused".equals(row.getState())) refused = true;
                    if ("auth".equals(row.getState())) signIn = true;
                }
                bind.sharesRevocationPending.setVisibility(hasPending ? View.VISIBLE : View.GONE);
                bind.sharesRevocationPending.setText(refused ? R.string.share_revoke_pending_failure : signIn ? R.string.share_revoke_sign_in : R.string.share_revoke_pending);
                if (hadPending[0] && !hasPending) homeViewModel.refreshSharesAfterWrite(getViewLifecycleOwner());
                hadPending[0] = hasPending;
            });
        }

        SnapHelper starredTrackSnapHelper = new PagerSnapHelper();
        starredTrackSnapHelper.attachToRecyclerView(bind.sharesRecyclerView);

        bind.sharesRecyclerView.addItemDecoration(
                new DotsIndicatorDecoration(
                        getResources().getDimensionPixelSize(R.dimen.radius),
                        getResources().getDimensionPixelSize(R.dimen.radius) * 4,
                        getResources().getDimensionPixelSize(R.dimen.dots_height),
                        requireContext().getResources().getColor(R.color.titleTextColor, null),
                        requireContext().getResources().getColor(R.color.titleTextColor, null))
        );
    }

    // The sections follow the offline mode by themselves; this only lets the view model reload the
    // sections that failed while offline once the app is back online.
    private void initOfflineModeListener() {
        com.gesaracino.cithara.library.server.ActiveServer.serverIdLiveData().observe(getViewLifecycleOwner(), server -> {
            java.util.Map<String, Long> counts = com.gesaracino.cithara.library.LibraryGraph.getServerChangeCounter().getCounts().getValue();
            if (homeViewModel.onServerChanges(getViewLifecycleOwner(), counts)) {
                homeViewModel.reloadContinueListening();
                syncBookmarks(true);
            }
        });
        com.gesaracino.cithara.library.LibraryGraph.getServerChangeCounter().countsLiveData().observe(getViewLifecycleOwner(), counts -> {
            if (homeViewModel.onServerChanges(getViewLifecycleOwner(), counts)) {
                homeViewModel.reloadContinueListening();
                syncBookmarks(true);
            }
        });
        NetworkGraph.getOfflineMode().reconnectsLiveData().observe(getViewLifecycleOwner(), reconnects ->
                homeViewModel.onReconnects(getViewLifecycleOwner(), reconnects));
    }

    /** After the sections' own observers: the page says what happened over what they drew. */
    private void initPull() {
        homeViewModel.setPullOwner(getViewLifecycleOwner());
        PullController pull = homeViewModel.getPull();
        ListRetry.onTap(bind.homeMusicPullRetry, R.string.home_section_music, pull::pullByTap);
        pull.getState().observe(getViewLifecycleOwner(), state -> showSections());
        PullBinding.bind(this, bind.homeMusicSwipeRefresh, pull, true, pageSpeaks,
                () -> homeViewModel.refreshAll(getViewLifecycleOwner()));
    }

    /** Draws every section by its state, then the page's own line when no section has anything saved. */
    private void showSections() {
        if (bind == null) return;

        List<Pair<SectionState, View>> notices = new ArrayList<>();
        for (HomeSection section : pageSections) {
            SectionState state = section.state.getValue();
            if (state != null) SectionViews.apply(state, section.sector, section.content, section.notice);
            if (section.sector == bind.sharesSector) showSharesState();
            notices.add(new Pair<>(state, section.notice));
        }
        PullState pull = homeViewModel.getPull().getState().getValue();
        pageSpeaks.setValue(PullPage.applySections(notices, pull, bind.homeMusicPullNotice, bind.homeMusicPullRetry));
        // One thing is asked again at a time: the page's Retry stands for the shares' own.
        if (bind.homeMusicPullNotice.getVisibility() == View.VISIBLE) bind.sharesRetry.setVisibility(View.GONE);
    }

    /** The Shares section: as the others, plus what a list only the server has says, and its Retry. */
    private void showSharesState() {
        SectionState state = homeViewModel.getSharesState().getValue();
        if (bind == null || state == null) return;

        ListRetry.apply(state, bind.sharesNotice, bind.sharesRetry,
                Boolean.TRUE.equals(homeViewModel.getSharesAnsweredWithoutList().getValue()), R.string.share_list_missing);
    }

    /** Shows a section as its state says (see SectionViews), and keeps it for the pull's page. */
    private void observeSectionState(LiveData<SectionState> state, View sector, View content, TextView notice) {
        pageSections.add(new HomeSection(state, sector, content, notice));
        state.observe(getViewLifecycleOwner(), sectionState -> showSections());
    }

    private static final class HomeSection {
        final LiveData<SectionState> state;
        final View sector;
        final View content;
        final TextView notice;

        HomeSection(LiveData<SectionState> state, View sector, View content, TextView notice) {
            this.state = state;
            this.sector = sector;
            this.content = content;
            this.notice = notice;
        }
    }

    private void initMusicFolderChangeListener() {
        mainViewModel.getActiveMusicFolderId().observe(getViewLifecycleOwner(), musicFolderId ->
                homeViewModel.reloadIfMusicFolderChanged(getViewLifecycleOwner()));
    }

    private void initHomeReorganizer() {
        final Handler handler = new Handler();
        final Runnable runnable = () -> {
            if (bind != null) bind.homeSectorRearrangementButton.setVisibility(View.VISIBLE);
        };
        handler.postDelayed(runnable, 5000);

        bind.homeSectorRearrangementButton.setOnClickListener(v -> {
            HomeRearrangementDialog dialog = new HomeRearrangementDialog();
            dialog.show(requireActivity().getSupportFragmentManager(), null);
        });
    }

    private void refreshSharesView() {
        final Handler handler = new Handler();
        final Runnable runnable = () -> {
            if (getView() != null && bind != null && Preferences.isSharingEnabled()
                    && homeViewModel.isHomeSectorEnabled(Constants.HOME_SECTOR_SHARED)) {
                homeViewModel.refreshSharesOnReturn(getViewLifecycleOwner());
            }
        };
        handler.postDelayed(runnable, 100);
    }

    private void setSlideViewOffset(ViewPager2 viewPager, float pageOffset, float pageMargin) {
        viewPager.setPageTransformer((page, position) -> {
            float myOffset = position * -(2 * pageOffset + pageMargin);
            if (viewPager.getOrientation() == ViewPager2.ORIENTATION_HORIZONTAL) {
                if (ViewCompat.getLayoutDirection(viewPager) == ViewCompat.LAYOUT_DIRECTION_RTL) {
                    page.setTranslationX(-myOffset);
                } else {
                    page.setTranslationX(myOffset);
                }
            } else {
                page.setTranslationY(myOffset);
            }
        });
    }

    // True while a coalesced home-tree rebuild is already posted, so the burst of reorder()
    // calls that the ~24 async section loads fire at app open collapses into one rebuild/frame.
    private boolean reorderRequested = false;

    public void reorder() {
        // One rebuild per frame at most. Every section load that finishes calls this, and each
        // call used to removeAllViews() + re-add the whole Home tree (~17 nested RecyclerViews).
        // The short-circuit below skips even that when the visible set hasn't changed.
        //
        // Note for the next reader: I first sold this as the fix for the "isn't responding" ANR
        // on app open, and that was wrong. The ANRs kept happening after this landed, and an
        // instrumented build never logged a single reorder() on the reproduce path. The Home tab
        // is drowning in memory pressure from full-resolution cover art, which is a separate
        // problem. This just stops doing the same rebuild many times over - a cheap win, not the
        // ANR fix.
        if (bind == null || homeViewModel.getHomeSectorList() == null) return;
        if (reorderRequested) return;
        reorderRequested = true;
        bind.homeLinearLayoutContainer.post(() -> {
            reorderRequested = false;
            reorderNow();
        });
    }

    private void reorderNow() {
        if (bind == null || homeViewModel.getHomeSectorList() == null) return;

        ArrayList<View> desired = buildDesiredOrder();

        // No change to the visible/ordered set -> nothing to rebuild. Section adapters already
        // update their own rows via setItems(); a reorder is only needed when the set of visible
        // sector views (or their order) changes.
        ViewGroup container = bind.homeLinearLayoutContainer;
        if (container.getChildCount() == desired.size()) {
            boolean unchanged = true;
            for (int i = 0; i < desired.size(); i++) {
                if (container.getChildAt(i) != desired.get(i)) {
                    unchanged = false;
                    break;
                }
            }
            if (unchanged) return;
        }

        container.removeAllViews();
        for (View v : desired) {
            container.addView(v);
        }
    }

    private ArrayList<View> buildDesiredOrder() {
        ArrayList<View> desired = new ArrayList<>();
        desired.add(bind.homeMusicPullNotice);
        desired.add(bind.homeMusicPullRetry);

        if (bind.homeDownloadRow.getVisibility() == View.VISIBLE) {
            desired.add(bind.homeDownloadRow);
        }

        for (HomeSector sector : homeViewModel.getHomeSectorList()) {
            if (!sector.isVisible()) continue;

            switch (sector.getId()) {
                case Constants.HOME_SECTOR_DISCOVERY:
                    desired.add(bind.homeDiscoverSector);
                    break;
                case Constants.HOME_SECTOR_CONTINUE_LISTENING:
                    desired.add(bind.homeContinueListeningSector);
                    break;
                case Constants.HOME_SECTOR_MADE_FOR_YOU:
                    desired.add(bind.homeSimilarTracksSector);
                    break;
                case Constants.HOME_SECTOR_BEST_OF:
                    desired.add(bind.homeBestOfArtistSector);
                    break;
                case Constants.HOME_SECTOR_TOP_SONGS:
                    desired.add(bind.homeGridTracksSector);
                    break;
                case Constants.HOME_SECTOR_STARRED_TRACKS:
                    desired.add(bind.starredTracksSector);
                    break;
                case Constants.HOME_SECTOR_STARRED_ALBUMS:
                    desired.add(bind.starredAlbumsSector);
                    break;
                case Constants.HOME_SECTOR_STARRED_ARTISTS:
                    desired.add(bind.starredArtistsSector);
                    break;
                case Constants.HOME_SECTOR_NEW_RELEASES:
                    desired.add(bind.homeNewReleasesSector);
                    break;
                case Constants.HOME_SECTOR_FLASHBACK:
                    desired.add(bind.homeFlashbackSector);
                    break;
                case Constants.HOME_SECTOR_MOST_PLAYED:
                    desired.add(bind.homeMostPlayedAlbumsSector);
                    break;
                case Constants.HOME_SECTOR_LAST_PLAYED:
                    desired.add(bind.homeRecentlyPlayedAlbumsSector);
                    break;
                case Constants.HOME_SECTOR_RECENTLY_ADDED:
                    desired.add(bind.homeRecentlyAddedAlbumsSector);
                    break;
                case Constants.HOME_SECTOR_PINNED_PLAYLISTS:
                    desired.add(bind.pinnedPlaylistsSector);
                    break;
                case Constants.HOME_SECTOR_SHARED:
                    desired.add(bind.sharesSector);
                    break;
            }
        }

        desired.add(bind.homeSectorRearrangementButton);
        return desired;
    }

    private void showPopupMenu(View view, int menuResource) {
        PopupMenu popup = new PopupMenu(requireContext(), view);
        popup.getMenuInflater().inflate(menuResource, popup.getMenu());

        popup.setOnMenuItemClickListener(menuItem -> {
            if (menuItem.getItemId() == R.id.menu_last_week_name) {
                homeViewModel.changeChronologyPeriod(TopSongsSection.PERIOD_WEEK);
                setTopSongsPeriod(R.string.home_top_songs_period_week);
                return true;
            } else if (menuItem.getItemId() == R.id.menu_last_month_name) {
                homeViewModel.changeChronologyPeriod(TopSongsSection.PERIOD_MONTH);
                setTopSongsPeriod(R.string.home_top_songs_period_month);
                return true;
            } else if (menuItem.getItemId() == R.id.menu_last_year_name) {
                homeViewModel.changeChronologyPeriod(TopSongsSection.PERIOD_YEAR);
                setTopSongsPeriod(R.string.home_top_songs_period_year);
                return true;
            }

            return false;
        });

        ChoiceMenu.show(popup, ChoiceMenu.topSongsPeriodItem(topSongsPeriod));
    }

    @StringRes
    private static int topSongsPeriodLabel(@Nullable Integer period) {
        if (period != null && period == TopSongsSection.PERIOD_MONTH) return R.string.home_top_songs_period_month;
        if (period != null && period == TopSongsSection.PERIOD_YEAR) return R.string.home_top_songs_period_year;
        return R.string.home_top_songs_period_week;
    }

    /** The chip of "Your top songs" shows the period of the list: the text is short, the description says what it is. */
    private void setTopSongsPeriod(@StringRes int period) {
        topSongsPeriod = period;
        String label = getString(period);
        bind.topSongsPeriodButton.setText(label);
        bind.topSongsPeriodButton.setContentDescription(getString(R.string.home_top_songs_period_description, label));
    }

    private void refreshPlaylistView() {
        final Handler handler = new Handler();

        final Runnable runnable = () -> {
            if (getView() != null && bind != null && homeViewModel != null) {
                // Re-read the local sort preference after returning from another screen.
                homeViewModel.refreshPinnedPlaylists();
            }
        };

        handler.postDelayed(runnable, 100);
    }

    private void initializeMediaBrowser() {
        mediaBrowserListenableFuture = new MediaBrowser.Builder(requireContext(), new SessionToken(requireContext(), new ComponentName(requireContext(), MediaService.class))).buildAsync();
    }

    private void releaseMediaBrowser() {
        MediaBrowser.releaseFuture(mediaBrowserListenableFuture);
    }

    public void onMediaClick(Bundle bundle) {
        if (bundle.containsKey(Constants.MEDIA_MIX)) {
            Child track = bundle.getParcelable(Constants.TRACK_OBJECT);

            if (mediaBrowserListenableFuture != null) {
                followMix(homeViewModel.startMix(track), R.string.bottom_sheet_generating_instant_mix);
            }
        } else if (bundle.containsKey(Constants.MEDIA_CHRONOLOGY)) {
            List<Child> media = bundle.getParcelableArrayList(Constants.TRACKS_OBJECT);
            MediaManager.startQueue(mediaBrowserListenableFuture, media, bundle.getInt(Constants.ITEM_POSITION));
            activity.setBottomSheetInPeek(true);
        } else {
            MediaManager.startQueue(mediaBrowserListenableFuture, bundle.getParcelableArrayList(Constants.TRACKS_OBJECT), bundle.getInt(Constants.ITEM_POSITION));
            activity.setBottomSheetInPeek(true);
        }
        // A section the user turned off is not set up, so it has no adapter.
        if (topSongAdapter != null) topSongAdapter.notifyDataSetChanged();
        if (starredSongAdapter != null) starredSongAdapter.notifyDataSetChanged();
    }

    /**
     * What a tap on Best of, Discovery or Made for you shows: {@code starting} while it is decided
     * (not when it was decided at the tap, as an offline mix is), then the queue it starts, or the
     * reason nothing plays. The decisions are the view model's (see HomeMixes), and so is "the
     * newest tap wins": the result of an earlier tap never arrives here.
     */
    private void followMix(LiveData<MixStart> start, @StringRes int starting) {
        if (start.getValue() == null) ActionFeedback.show(activity, starting);
        SignedInAccount askedBy = SignedInAccount.Companion.current();

        start.observe(getViewLifecycleOwner(), result -> {
            // An answer that arrives after a change of account is for the account that asked, and is dropped.
            if (!SignedInAccount.isInUse(askedBy)) return;
            if (result instanceof MixStart.Play) {
                MediaManager.startQueue(mediaBrowserListenableFuture, ((MixStart.Play) result).getSongs(), 0);
                activity.setBottomSheetInPeek(true);
            } else if (result instanceof MixStart.Say) {
                ActionFeedback.show(activity, ((MixStart.Say) result).getMessage());
            }
        });
    }

    @Override
    public void onMediaLongClick(Bundle bundle) {
        Navigation.findNavController(requireView()).navigate(R.id.songBottomSheetDialog, bundle);
    }

    @Override
    public void onAlbumClick(Bundle bundle) {
        Navigation.findNavController(requireView()).navigate(R.id.albumPageFragment, bundle);
    }

    @Override
    public void onAlbumLongClick(Bundle bundle) {
        Navigation.findNavController(requireView()).navigate(R.id.albumBottomSheetDialog, bundle);
    }

    @Override
    public void onArtistClick(Bundle bundle) {
        if (bundle.containsKey(Constants.MEDIA_BEST_OF) && bundle.getBoolean(Constants.MEDIA_BEST_OF)) {
            ArtistID3 artist = bundle.getParcelable(Constants.ARTIST_OBJECT);
            if (artist == null) return;
            if (mediaBrowserListenableFuture != null) {
                followMix(homeViewModel.startBestOf(artist), R.string.artist_adapter_radio_station_starting);
            }
        } else {
            Navigation.findNavController(requireView()).navigate(R.id.artistPageFragment, bundle);
        }
    }

    @Override
    public void onArtistLongClick(Bundle bundle) {
        Navigation.findNavController(requireView()).navigate(R.id.artistBottomSheetDialog, bundle);
    }

    @Override
    public void onYearClick(Bundle bundle) {
        Navigation.findNavController(requireView()).navigate(R.id.songListPageFragment, bundle);
    }

    @Override
    public void onShareClick(Bundle bundle) {
        Share share = bundle.getParcelable(Constants.SHARE_OBJECT);
        Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse(share.getUrl())).setFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        startActivity(intent);
    }

    @Override
    public void onPlaylistClick(Bundle bundle) {
        Navigation.findNavController(requireView()).navigate(R.id.playlistPageFragment, bundle);
    }

    @Override
    public void onPlaylistLongClick(Bundle bundle) {
        Navigation.findNavController(requireView()).navigate(R.id.playlistRowBottomSheetDialog, bundle);
    }


    @Override
    public void onShareLongClick(Bundle bundle) {
        Navigation.findNavController(requireView()).navigate(R.id.shareBottomSheetDialog, bundle);
    }

    private void observeStarredSongsPlayback() {
        playbackViewModel.getCurrentSongId().observe(getViewLifecycleOwner(), id -> {
            if (starredSongAdapter != null) {
                Boolean playing = playbackViewModel.getIsPlaying().getValue();
                starredSongAdapter.setPlaybackState(id, playing != null && playing);
            }
        });
        playbackViewModel.getIsPlaying().observe(getViewLifecycleOwner(), playing -> {
            if (starredSongAdapter != null) {
                String id = playbackViewModel.getCurrentSongId().getValue();
                starredSongAdapter.setPlaybackState(id, playing != null && playing);
            }
        });
    }

    private void observeTopSongsPlayback() {
        playbackViewModel.getCurrentSongId().observe(getViewLifecycleOwner(), id -> {
            if (topSongAdapter != null) {
                Boolean playing = playbackViewModel.getIsPlaying().getValue();
                topSongAdapter.setPlaybackState(id, playing != null && playing);
            }
        });
        playbackViewModel.getIsPlaying().observe(getViewLifecycleOwner(), playing -> {
            if (topSongAdapter != null) {
                String id = playbackViewModel.getCurrentSongId().getValue();
                topSongAdapter.setPlaybackState(id, playing != null && playing);
            }
        });
    }

    private void reapplyStarredSongsPlayback() {
        if (starredSongAdapter != null) {
            String id = playbackViewModel.getCurrentSongId().getValue();
            Boolean playing = playbackViewModel.getIsPlaying().getValue();
            starredSongAdapter.setPlaybackState(id, playing != null && playing);
        }
    }

    private void reapplyTopSongsPlayback() {
        if (topSongAdapter != null) {
            String id = playbackViewModel.getCurrentSongId().getValue();
            Boolean playing = playbackViewModel.getIsPlaying().getValue();
            topSongAdapter.setPlaybackState(id, playing != null && playing);
        }
    }

    private void setTopSongsMediaBrowserListenableFuture() {
        topSongAdapter.setMediaBrowserListenableFuture(mediaBrowserListenableFuture);
    }

    private void setStarredSongsMediaBrowserListenableFuture() {
        starredSongAdapter.setMediaBrowserListenableFuture(mediaBrowserListenableFuture);
    }

    @Override
    public void scrollToTop() {
        if (bind != null) bind.fragmentHomeNestedScrollView.smoothScrollTo(0, 0);
    }
}
