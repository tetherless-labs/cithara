package com.gesaracino.cithara.ui.fragment;

import android.content.ComponentName;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.util.Log;
import android.view.LayoutInflater;
import android.view.Menu;
import android.view.MenuInflater;
import android.view.MenuItem;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ToggleButton;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.fragment.app.Fragment;
import com.gesaracino.cithara.ui.section.ListRetry;
import com.gesaracino.cithara.ui.section.SectionState;
import com.gesaracino.cithara.viewmodel.PullController;
import com.gesaracino.cithara.viewmodel.PullState;
import androidx.lifecycle.MutableLiveData;
import com.gesaracino.cithara.ui.offline.OfflineStatusChip;
import com.gesaracino.cithara.ui.offline.TopBarStatusChip;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.Observer;
import androidx.lifecycle.ViewModelProvider;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.session.MediaBrowser;
import androidx.media3.session.SessionToken;
import androidx.navigation.Navigation;
import androidx.recyclerview.widget.LinearLayoutManager;

import com.gesaracino.cithara.R;
import com.gesaracino.cithara.core.network.NetworkGraph;
import com.gesaracino.cithara.databinding.FragmentAlbumPageBinding;
import com.gesaracino.cithara.glide.CustomGlideRequest;
import com.gesaracino.cithara.interfaces.ClickCallback;
import com.gesaracino.cithara.library.album.TracksState;
import com.gesaracino.cithara.subsonic.models.AlbumID3;
import com.gesaracino.cithara.subsonic.models.ArtistID3;
import com.gesaracino.cithara.subsonic.models.Child;
import com.gesaracino.cithara.service.MediaManager;
import com.gesaracino.cithara.service.MediaService;
import com.gesaracino.cithara.ui.activity.MainActivity;
import com.gesaracino.cithara.ui.feedback.ActionFeedback;
import com.gesaracino.cithara.ui.feedback.OfflineNotice;
import com.gesaracino.cithara.ui.adapter.SongHorizontalAdapter;
import com.gesaracino.cithara.ui.fragment.bottomsheetdialog.AlbumBottomSheetDialog;
import com.gesaracino.cithara.ui.itemmenu.PageTray;
import com.gesaracino.cithara.ui.section.ScreenViews;
import com.gesaracino.cithara.ui.section.ScrolledPageTitle;
import com.gesaracino.cithara.repository.AssetLookup;
import com.gesaracino.cithara.util.AssetLinkOutcome;
import com.gesaracino.cithara.util.AssetLinkUtil;
import com.gesaracino.cithara.util.Constants;
import com.gesaracino.cithara.util.MusicUtil;
import com.gesaracino.cithara.util.Preferences;
import com.gesaracino.cithara.viewmodel.AlbumPageViewModel;
import com.gesaracino.cithara.viewmodel.PlaybackViewModel;
import com.gesaracino.cithara.util.FavoriteRegistry;
import com.google.common.util.concurrent.ListenableFuture;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

@UnstableApi
public class AlbumPageFragment extends Fragment implements ClickCallback {
    private FragmentAlbumPageBinding bind;
    private MainActivity activity;
    private AlbumPageViewModel albumPageViewModel;
    /** Whether the page itself says what happened to the pull; see {@link PullBinding}. */
    private final MutableLiveData<Boolean> pageSpeaks = new MutableLiveData<>();
    private PlaybackViewModel playbackViewModel;
    private SongHorizontalAdapter songHorizontalAdapter;
    private ListenableFuture<MediaBrowser> mediaBrowserListenableFuture;
    private LiveData<AssetLookup<ArtistID3>> pendingArtist;
    private Observer<AssetLookup<ArtistID3>> pendingArtistObserver;
    private Observer<List<Child>> songsObserver;
    private boolean albumRemovedHandled;
    // The album of the header, and how many of its songs the page shows from this phone (null: the album itself).
    private AlbumID3 headerAlbum;
    private Integer savedOnlyCount;

    /** @noinspection deprecation*/
    @Override
    public void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setHasOptionsMenu(true);
    }

    /**
     * The ⋮ opens the album's menu, the same sheet as from an album's ⋮ in any list.
     * @noinspection deprecation
     */
    @Override
    public void onCreateOptionsMenu(@NonNull Menu menu, @NonNull MenuInflater inflater) {
        super.onCreateOptionsMenu(menu, inflater);
        inflater.inflate(R.menu.album_page_menu, menu);
    }

    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, ViewGroup container, Bundle savedInstanceState) {
        activity = (MainActivity) getActivity();

        bind = FragmentAlbumPageBinding.inflate(inflater, container, false);
        View view = bind.getRoot();
        OfflineStatusChip.bindPage(bind.offlineStatusChip.getRoot(), this);

        albumPageViewModel = new ViewModelProvider(requireActivity()).get(AlbumPageViewModel.class);
        playbackViewModel = new ViewModelProvider(requireActivity()).get(PlaybackViewModel.class);

        Bundle args = getArguments();
        if (args == null) {
            Log.e("AlbumPageFragment", "Arguments are null after process restoration.");
            if (activity != null && activity.navController != null) activity.navController.navigateUp();
            return view;
        }

        AlbumID3 albumArg = args.getParcelable(Constants.ALBUM_OBJECT);
        if (albumArg == null) {
            if (activity != null && activity.navController != null) activity.navController.navigateUp();
            return view;
        }

        albumRemovedHandled = false;
        init(view, albumArg);
        initAppBar();
        initAlbumInfoTextButton();
        initAlbumNotes();
        initMusicButton();
        initBackCover();
        initSongsView();
        initTracksState();
        initSwipeRefresh();

        return view;
    }

    @Override
    public void onStart() {
        super.onStart();

        initializeMediaBrowser();

        MediaManager.registerPlaybackObserver(mediaBrowserListenableFuture, playbackViewModel);
        observePlayback();
    }

    public void onResume() {
        super.onResume();
        if (songHorizontalAdapter != null) setMediaBrowserListenableFuture();
    }

    @Override
    public void onStop() {
        releaseMediaBrowser();
        super.onStop();
    }

    @Override
    public void onDestroyView() {
        removePendingArtistObserver();
        super.onDestroyView();
        bind = null;
    }

    private void removePendingArtistObserver() {
        if (pendingArtist != null && pendingArtistObserver != null) {
            pendingArtist.removeObserver(pendingArtistObserver);
        }
        pendingArtist = null;
        pendingArtistObserver = null;
    }

    /** @noinspection deprecation*/
    @Override
    public boolean onOptionsItemSelected(@NonNull MenuItem item) {
        if (item.getItemId() == R.id.action_more_options) {
            AlbumID3 album = albumPageViewModel.getAlbum().getValue();
            if (album == null) return true;

            Bundle bundle = new Bundle();
            bundle.putParcelable(Constants.ALBUM_OBJECT, album.strippedForNav());
            PageTray.open(this, R.id.albumPageFragment, R.id.albumBottomSheetDialog, bundle);
            return true;
        }

        return false;
    }

    private void init(View view, AlbumID3 albumArg) {
        albumPageViewModel.setAlbum(getViewLifecycleOwner(), albumArg);
        ToggleButton favoriteToggle = view.findViewById(R.id.button_favorite);
        final Boolean[] saved = {null};
        Runnable updateFavorite = () -> {
            AlbumID3 album = albumPageViewModel.getAlbum().getValue();
            if (album == null) album = albumArg;
            favoriteToggle.setChecked(com.gesaracino.cithara.library.favorites.SavedFavorite.resolve(
                    FavoriteRegistry.Kind.ALBUM, album.getId(), saved[0], album.getStarred() != null));
        };
        updateFavorite.run();
        com.gesaracino.cithara.library.favorites.SavedFavorite.observe(FavoriteRegistry.Kind.ALBUM, albumArg.getId())
                .observe(getViewLifecycleOwner(), value -> { saved[0] = value; updateFavorite.run(); });
        favoriteToggle.setOnClickListener(v -> {
            albumPageViewModel.setFavorite(!favoriteToggle.isChecked(), OfflineNotice.likeTapped(getActivity(), favoriteToggle.isChecked()));
        });
        albumPageViewModel.getAlbum().observe(getViewLifecycleOwner(), album -> updateFavorite.run());
        // The album's menu has the heart too: what was chosen there shows here once it closes.
        PageTray.onClosed(this, AlbumBottomSheetDialog.class, () -> {
            AlbumID3 album = albumPageViewModel.getAlbum().getValue();
            if (bind == null || album == null) return;
            updateFavorite.run();
        });
    }

    private void initAppBar() {
        activity.setSupportActionBar(bind.animToolbar);

        if (activity.getSupportActionBar() != null) {
            activity.getSupportActionBar().setDisplayHomeAsUpEnabled(true);
            activity.getSupportActionBar().setDisplayShowHomeEnabled(true);

        }

        // The name is the big title under the cover; the bar shows it only once that has scrolled away.
        ScrolledPageTitle pageTitle = new ScrolledPageTitle(bind.animToolbar, bind.albumNameLabel);
        // The connection chip sits in the title's slot while the bar has no title, under it once the name is there.
        TopBarStatusChip.Controller chipBar = TopBarStatusChip.attachScrolled(bind.animToolbar, bind.offlineStatusChip.getRoot());
        pageTitle.setOnNameInBarChanged(chipBar::setNameInBar);
        bind.appBarLayout.addOnOffsetChangedListener((appBar, offset) -> pageTitle.setScrolled(-offset));
        View infoScrollView = bind.getRoot().findViewById(R.id.album_info_scroll_view);
        if (infoScrollView instanceof androidx.core.widget.NestedScrollView) {
            ((androidx.core.widget.NestedScrollView) infoScrollView).setOnScrollChangeListener(
                    (androidx.core.widget.NestedScrollView.OnScrollChangeListener) (v, x, y, oldX, oldY) -> pageTitle.setScrolled(y));
        }

        albumPageViewModel.getAlbum().observe(getViewLifecycleOwner(), album -> {
            if (bind != null && album != null) {
                pageTitle.setName(album.getName());

                bind.albumNameLabel.setText(album.getName());
                bind.albumArtistLabel.setText(album.getArtist());
                AssetLinkUtil.applyLinkAppearance(bind.albumArtistLabel);
                AssetLinkUtil.AssetLink artistLink = buildArtistLink(album);
                bind.albumArtistLabel.setOnLongClickListener(v -> {
                    if (artistLink != null) {
                        AssetLinkUtil.copyToClipboard(requireContext(), artistLink);
                        ActionFeedback.show(requireActivity(), getString(R.string.asset_link_copied_toast, artistLink.id));
                        return true;
                    }
                    return false;
                });
                bind.albumReleaseYearLabel.setText(album.getYear() != 0 ? String.valueOf(album.getYear()) : "");
                if (album.getYear() != 0) {
                    bind.albumReleaseYearLabel.setVisibility(View.VISIBLE);
                    AssetLinkUtil.applyLinkAppearance(bind.albumReleaseYearLabel);
                    bind.albumReleaseYearLabel.setOnClickListener(v -> openYearLink(album.getYear()));
                    bind.albumReleaseYearLabel.setOnLongClickListener(v -> {
                        AssetLinkUtil.AssetLink yearLink = buildYearLink(album.getYear());
                        if (yearLink != null) {
                            AssetLinkUtil.copyToClipboard(requireContext(), yearLink);
                            ActionFeedback.show(requireActivity(), getString(R.string.asset_link_copied_toast, yearLink.id));
                        }
                        return true;
                    });
                } else {
                    bind.albumReleaseYearLabel.setVisibility(View.GONE);
                    bind.albumReleaseYearLabel.setOnClickListener(null);
                    bind.albumReleaseYearLabel.setOnLongClickListener(null);
                    AssetLinkUtil.clearLinkAppearance(bind.albumReleaseYearLabel);
                }
                headerAlbum = album;
                bindSongCount();
                if (album.getGenre() != null && !album.getGenre().isEmpty()) {
                    bind.albumGenresTextview.setText(album.getGenre());
                    bind.albumGenresTextview.setVisibility(View.VISIBLE);
                }
                else{
                    bind.albumGenresTextview.setVisibility(View.GONE);
                }

                if (album.getReleaseDate() != null && album.getOriginalReleaseDate() != null) {
                    if (album.getReleaseDate().getFormattedDate() != null || album.getOriginalReleaseDate().getFormattedDate() != null)
                        bind.albumReleaseYearsTextview.setVisibility(View.VISIBLE);
                    else
                        bind.albumReleaseYearsTextview.setVisibility(View.GONE);

                    if (album.getReleaseDate().getFormattedDate() == null || album.getOriginalReleaseDate().getFormattedDate() == null) {
                        bind.albumReleaseYearsTextview.setText(getString(R.string.album_page_release_date_label, album.getReleaseDate() != null ? album.getReleaseDate().getFormattedDate() : album.getOriginalReleaseDate().getFormattedDate()));
                    }

                    if (album.getReleaseDate().getFormattedDate() != null && album.getOriginalReleaseDate().getFormattedDate() != null) {
                        if (Objects.equals(album.getReleaseDate().getYear(), album.getOriginalReleaseDate().getYear()) && Objects.equals(album.getReleaseDate().getMonth(), album.getOriginalReleaseDate().getMonth()) && Objects.equals(album.getReleaseDate().getDay(), album.getOriginalReleaseDate().getDay())) {
                            bind.albumReleaseYearsTextview.setText(getString(R.string.album_page_release_date_label, album.getReleaseDate().getFormattedDate()));
                        } else {
                            bind.albumReleaseYearsTextview.setText(getString(R.string.album_page_release_dates_label, album.getReleaseDate().getFormattedDate(), album.getOriginalReleaseDate().getFormattedDate()));
                        }
                    }
                }
            }
        });

        bind.animToolbar.setNavigationOnClickListener(v -> activity.navController.navigateUp());

        Objects.requireNonNull(bind.animToolbar.getOverflowIcon()).setTint(requireContext().getResources().getColor(R.color.titleTextColor, null));

        bind.albumOtherInfoButton.setOnClickListener(v -> {
            if (bind.albumDetailView.getVisibility() == View.GONE) {
                bind.albumDetailView.setVisibility(View.VISIBLE);
                bind.albumNameLabel.setMaxLines(Integer.MAX_VALUE);
            } else if (bind.albumDetailView.getVisibility() == View.VISIBLE) {
                bind.albumDetailView.setVisibility(View.GONE);
                bind.albumNameLabel.setMaxLines(2);
            }
        });

        if(Preferences.showAlbumDetail()){
            bind.albumDetailView.setVisibility(View.VISIBLE);
        }
    }

    private void initAlbumInfoTextButton() {
        bind.albumArtistLabel.setOnClickListener(v -> openArtist());
    }

    private void openArtist() {
        removePendingArtistObserver();
        pendingArtist = albumPageViewModel.getArtist();
        pendingArtistObserver = lookup -> {
            removePendingArtistObserver();
            if (lookup == null) return;
            if (lookup.status == AssetLookup.Status.NOT_FOUND) {
                // The server says the artist is gone: say so, and do not open a page for it.
                ActionFeedback.show(getActivity(), AssetLinkOutcome.artistFailureMessage(lookup.status, R.string.album_error_retrieving_artist));
                return;
            }
            ArtistID3 artist = AssetLinkOutcome.navigates(lookup.status) ? lookup.value : null;
            if (artist == null) {
                // No way to open the page: neither the server, the phone nor the album knows the artist.
                ActionFeedback.show(getActivity(), R.string.album_error_retrieving_artist, R.string.action_feedback_retry, () -> {
                    if (isAdded() && bind != null) openArtist();
                });
                return;
            }

            Bundle bundle = new Bundle();
            bundle.putParcelable(Constants.ARTIST_OBJECT, artist.strippedForNav());
            activity.navController.navigate(R.id.action_albumPageFragment_to_artistPageFragment, bundle);
        };
        pendingArtist.observe(getViewLifecycleOwner(), pendingArtistObserver);
    }

    /**
     * The notes are a detail of the header: shown when there are some (the saved ones at once, the
     * server's answer when it comes) and hidden otherwise, with no notice. Not a section.
     */
    private void initAlbumNotes() {
        albumPageViewModel.getAlbumInfo().observe(getViewLifecycleOwner(), albumInfo -> {
            if (bind == null) return;

            if (AlbumPageViewModel.hasNotes(albumInfo)) {
                bind.albumNotesTextview.setVisibility(View.VISIBLE);
                bind.albumNotesTextview.setText(MusicUtil.forceReadableString(albumInfo.getNotes()));

                if (albumInfo.getLastFmUrl() != null && !albumInfo.getLastFmUrl().isEmpty()) {
                    bind.albumNotesTextview.setOnClickListener(v -> {
                        Intent intent = new Intent(Intent.ACTION_VIEW);
                        intent.setData(Uri.parse(albumInfo.getLastFmUrl()));
                        startActivity(intent);
                    });
                } else {
                    bind.albumNotesTextview.setOnClickListener(null);
                    bind.albumNotesTextview.setClickable(false);
                }
            } else {
                bind.albumNotesTextview.setVisibility(View.GONE);
                bind.albumNotesTextview.setOnClickListener(null);
                bind.albumNotesTextview.setClickable(false);
            }
        });

        // Asks again the notes that failed once the app leaves offline mode.
        com.gesaracino.cithara.library.server.ActiveServer.serverIdLiveData().observe(getViewLifecycleOwner(), server ->
                albumPageViewModel.onServerChanges(com.gesaracino.cithara.library.LibraryGraph.getServerChangeCounter().getCounts().getValue()));
        com.gesaracino.cithara.library.LibraryGraph.getServerChangeCounter().countsLiveData().observe(getViewLifecycleOwner(), albumPageViewModel::onServerChanges);
        NetworkGraph.getOfflineMode().reconnectsLiveData().observe(getViewLifecycleOwner(), albumPageViewModel::onReconnects);
    }

    /**
     * The count under the title: the album's songs and minutes, or "N of M songs saved" while the page
     * shows only the songs of this phone (M is left out when the album's size is not known).
     */
    private void bindSongCount() {
        if (bind == null || headerAlbum == null) return;
        AlbumID3 album = headerAlbum;
        if (savedOnlyCount != null) {
            String text = album.getSongCount() > 0
                    ? getString(R.string.album_page_songs_saved_of_total, savedOnlyCount, album.getSongCount())
                    : getResources().getQuantityString(R.plurals.album_page_song_count, savedOnlyCount, savedOnlyCount);
            bind.albumSongCountDurationTextview.setText(text);
            return;
        }
        bind.albumSongCountDurationTextview.setText(getString(R.string.album_page_song_minute_count,
                getResources().getQuantityString(R.plurals.album_page_song_count, album.getSongCount(), album.getSongCount()),
                getResources().getQuantityString(R.plurals.album_page_minute_count, album.getDuration() != null ? album.getDuration() / 60 : 0, album.getDuration() != null ? album.getDuration() / 60 : 0)));
    }

    private void initMusicButton() {
        albumPageViewModel.getAlbumSongLiveList().observe(getViewLifecycleOwner(), songs -> {
            if (bind != null && songs != null && !songs.isEmpty()) {
                bind.albumPagePlayButton.setEnabled(true);
                bind.albumPageShuffleButton.setEnabled(true);

                bind.albumPagePlayButton.setOnClickListener(v -> {
                    MediaManager.startQueue(mediaBrowserListenableFuture, songs, 0);
                    activity.setBottomSheetInPeek(true);
                });

                bind.albumPageShuffleButton.setOnClickListener(v -> {
                    // Shuffle a copy: the list is shared with the LiveData and the adapter.
                    // The minimum star rating applies to a shuffle (Play does not). If every song is
                    // filtered out nothing starts and the current queue is left alone.
                    List<Child> shuffled = MusicUtil.ratingFiltered(songs);
                    if (shuffled.isEmpty()) return;
                    Collections.shuffle(shuffled);
                    MediaManager.startQueue(mediaBrowserListenableFuture, shuffled, 0);
                    activity.setBottomSheetInPeek(true);
                });
            }

            if (bind != null && (songs == null || songs.isEmpty())) {
                bind.albumPagePlayButton.setEnabled(false);
                bind.albumPageShuffleButton.setEnabled(false);
            }
        });
    }

    private void initBackCover() {
        albumPageViewModel.getAlbum().observe(getViewLifecycleOwner(), album -> {
            if (bind != null && album != null) {
                CustomGlideRequest.Builder.fromPage(requireContext(), album.getCoverArtId(), CustomGlideRequest.ResourceType.Album).build().into(bind.albumCoverImageView);
            }
        });
    }

    private void initSongsView() {
        bind.songRecyclerView.setLayoutManager(new LinearLayoutManager(requireContext()));
        bind.songRecyclerView.setHasFixedSize(true);

        /* Edge-to-edge dynamic inset for bottom padding */
        bind.songRecyclerView.setClipToPadding(false);
        bind.songRecyclerView.post(() -> {
            if (bind == null) return;
            int peekHeight = (int) getResources().getDimension(R.dimen.bottom_sheet_behavior_peek_height);
            WindowInsetsCompat rootInsets = ViewCompat.getRootWindowInsets(
                    requireActivity().getWindow().getDecorView());
            int navBottom = rootInsets == null ? 0
                    : rootInsets.getInsets(WindowInsetsCompat.Type.systemBars()).bottom;
            bind.songRecyclerView.setPadding(
                    bind.songRecyclerView.getPaddingLeft(),
                    bind.songRecyclerView.getPaddingTop(),
                    bind.songRecyclerView.getPaddingRight(),
                    navBottom+peekHeight);
        });

        // Synchronize scrolling if info scroll view exists (landscape)
        if (bind.getRoot().findViewById(R.id.album_info_scroll_view) != null) {
            androidx.core.widget.NestedScrollView albumInfoScrollView = bind.getRoot().findViewById(R.id.album_info_scroll_view);
            bind.songRecyclerView.addOnScrollListener(new androidx.recyclerview.widget.RecyclerView.OnScrollListener() {
                @Override
                public void onScrolled(@NonNull androidx.recyclerview.widget.RecyclerView recyclerView, int dx, int dy) {
                    super.onScrolled(recyclerView, dx, dy);
                    albumInfoScrollView.scrollBy(0, dy);
                }
            });
        }

        // One adapter per view, created here: every later emission (a refresh, a reconnect
        // revalidation) gives it the new list and the scroll position stays.
        songHorizontalAdapter = new SongHorizontalAdapter(getViewLifecycleOwner(), this, false, false, null);
        bind.songRecyclerView.setAdapter(songHorizontalAdapter);
        // Offline, the songs that cannot play are dimmed (OUX-3.03).
        songHorizontalAdapter.enableOfflineDimming(getViewLifecycleOwner());

        // One songs observer per view; it always feeds the adapter.
        songsObserver = songs -> {
            if (songHorizontalAdapter != null) {
                songHorizontalAdapter.setItems(songs);
                reapplyPlayback();
            }
        };

        albumPageViewModel.getAlbum().observe(getViewLifecycleOwner(), album -> {
            if (bind != null && album != null) {
                songHorizontalAdapter.setAlbum(album);
                setMediaBrowserListenableFuture();
                reapplyPlayback();

                albumPageViewModel.getAlbumSongLiveList().removeObserver(songsObserver);
                albumPageViewModel.getAlbumSongLiveList().observe(getViewLifecycleOwner(), songsObserver);
            }
        });
    }

    /**
     * Pull to refresh. The layout is around the whole content under the toolbar, so the gesture
     * starts only when the app bar is expanded and the tracks (and, in landscape, the info pane)
     * are at their top. The pull is the view model's, which outlives this fragment.
     */
    private void initSwipeRefresh() {
        // album_info_scroll_view exists in landscape only.
        bind.albumPageSwipeRefresh.setScrollTargets(bind.appBarLayout, bind.songRecyclerView,
                bind.getRoot().findViewById(R.id.album_info_scroll_view));
        PullController pull = albumPageViewModel.getPull();
        ListRetry.onTap(bind.albumTracksRetry, R.string.search_title_album, pull::pullByTap);
        // Observed after the tracks' state, so the page says what happened over what that state drew.
        albumPageViewModel.getTracksSectionState().observe(getViewLifecycleOwner(), state -> showNothingSaved());
        pull.getState().observe(getViewLifecycleOwner(), state -> showNothingSaved());
        PullBinding.bind(this, bind.albumPageSwipeRefresh, pull, false, pageSpeaks);
    }

    private void showNothingSaved() {
        SectionState state = albumPageViewModel.getTracksSectionState().getValue();
        PullState pull = albumPageViewModel.getPull().getState().getValue();
        if (bind == null || state == null || pull == null) return;

        ScreenViews.apply(state, bind.songRecyclerView, bind.albumTracksEmptyLayout,
                bind.albumTracksMessageTextView, bind.albumTracksNoticeTextView, R.string.section_empty,
                false, R.string.section_saved_only_songs);
        pageSpeaks.setValue(PullPage.apply(state, pull, bind.albumTracksEmptyLayout,
                bind.albumTracksMessageTextView, bind.albumTracksRetry, R.string.section_empty));
    }

    private void initTracksState() {
        // "N of M songs saved" under the title while only the songs of this phone are shown.
        albumPageViewModel.getSavedOnlyCount().observe(getViewLifecycleOwner(), count -> {
            savedOnlyCount = count;
            bindSongCount();
        });

        // An album the server says is gone closes the page.
        albumPageViewModel.getTracksState().observe(getViewLifecycleOwner(), state -> {
            if (bind == null || state == null) return;

            if (state == TracksState.REMOVED && !albumRemovedHandled) {
                albumRemovedHandled = true;
                if (activity != null) {
                    ActionFeedback.show(activity, R.string.album_page_removed);
                    if (activity.navController != null) activity.navController.navigateUp();
                }
            }
        });
    }

    private void initializeMediaBrowser() {
        mediaBrowserListenableFuture = new MediaBrowser.Builder(requireContext(), new SessionToken(requireContext(), new ComponentName(requireContext(), MediaService.class))).buildAsync();
    }

    private void releaseMediaBrowser() {
        MediaBrowser.releaseFuture(mediaBrowserListenableFuture);
    }

    @Override
    public void onMediaClick(Bundle bundle) {
        MediaManager.startQueue(mediaBrowserListenableFuture, bundle.getParcelableArrayList(Constants.TRACKS_OBJECT), bundle.getInt(Constants.ITEM_POSITION));
        activity.setBottomSheetInPeek(true);
    }

    @Override
    public void onMediaLongClick(Bundle bundle) {
        Navigation.findNavController(requireView()).navigate(R.id.songBottomSheetDialog, bundle);
    }

    private void observePlayback() {
        playbackViewModel.getCurrentSongId().observe(getViewLifecycleOwner(), id -> {
            if (songHorizontalAdapter != null) {
                Boolean playing = playbackViewModel.getIsPlaying().getValue();
                songHorizontalAdapter.setPlaybackState(id, playing != null && playing);
            }
        });
        playbackViewModel.getIsPlaying().observe(getViewLifecycleOwner(), playing -> {
            if (songHorizontalAdapter != null) {
                String id = playbackViewModel.getCurrentSongId().getValue();
                songHorizontalAdapter.setPlaybackState(id, playing != null && playing);
            }
        });
    }

    private void reapplyPlayback() {
        if (songHorizontalAdapter != null) {
            String id = playbackViewModel.getCurrentSongId().getValue();
            Boolean playing = playbackViewModel.getIsPlaying().getValue();
            songHorizontalAdapter.setPlaybackState(id, playing != null && playing);
        }
    }

    private void setMediaBrowserListenableFuture() {
        songHorizontalAdapter.setMediaBrowserListenableFuture(mediaBrowserListenableFuture);
    }

    private void openYearLink(int year) {
        AssetLinkUtil.AssetLink link = buildYearLink(year);
        if (link != null) {
            activity.openAssetLink(link);
        }
    }

    private AssetLinkUtil.AssetLink buildYearLink(int year) {
        if (year <= 0) return null;
        return AssetLinkUtil.buildAssetLink(AssetLinkUtil.TYPE_YEAR, String.valueOf(year));
    }

    private AssetLinkUtil.AssetLink buildArtistLink(AlbumID3 album) {
        if (album == null || album.getArtistId() == null || album.getArtistId().isEmpty()) {
            return null;
        }
        return AssetLinkUtil.buildAssetLink(AssetLinkUtil.TYPE_ARTIST, album.getArtistId());
    }
}
