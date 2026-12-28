package com.gesaracino.cithara.ui.fragment;

import android.content.ComponentName;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.os.Bundle;
import android.text.Layout;
import android.util.Log;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ToggleButton;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.view.OneShotPreDrawListener;
import androidx.core.view.ViewCompat;
import androidx.core.widget.ImageViewCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.fragment.app.Fragment;
import kotlin.Pair;
import androidx.lifecycle.MutableLiveData;
import com.gesaracino.cithara.ui.section.ListRetry;
import com.gesaracino.cithara.ui.section.SectionState;
import com.gesaracino.cithara.viewmodel.PullController;
import com.gesaracino.cithara.ui.offline.ArtistHeaderChip;
import com.gesaracino.cithara.ui.offline.OfflineStatusChip;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.Observer;
import androidx.lifecycle.ViewModelProvider;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.session.MediaBrowser;
import androidx.media3.session.SessionToken;
import androidx.navigation.Navigation;
import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.LinearLayoutManager;

import com.gesaracino.cithara.R;
import com.gesaracino.cithara.core.network.NetworkGraph;
import com.gesaracino.cithara.databinding.FragmentArtistPageBinding;
import com.gesaracino.cithara.glide.CustomGlideRequest;
import com.gesaracino.cithara.helper.recyclerview.GridItemDecoration;
import com.gesaracino.cithara.library.artist.AlbumsState;
import com.gesaracino.cithara.interfaces.ClickCallback;
import com.gesaracino.cithara.library.server.ActiveServer;
import com.gesaracino.cithara.service.MediaManager;
import com.gesaracino.cithara.service.MediaService;
import com.gesaracino.cithara.subsonic.models.ArtistID3;
import com.gesaracino.cithara.subsonic.profile.ServerPolicies;
import com.gesaracino.cithara.subsonic.profile.ServerProfileStore;
import com.gesaracino.cithara.subsonic.models.Child;
import com.gesaracino.cithara.ui.activity.MainActivity;
import com.gesaracino.cithara.ui.feedback.ActionFeedback;
import com.gesaracino.cithara.ui.feedback.OfflineNotice;
import com.gesaracino.cithara.ui.adapter.AlbumCarouselAdapter;
import com.gesaracino.cithara.ui.adapter.AlbumSectionsAdapter;
import com.gesaracino.cithara.ui.adapter.ArtistCarouselAdapter;
import com.gesaracino.cithara.ui.adapter.SongHorizontalAdapter;
import com.gesaracino.cithara.ui.fragment.bottomsheetdialog.ArtistBottomSheetDialog;
import com.gesaracino.cithara.ui.itemmenu.ItemActions;
import com.gesaracino.cithara.ui.itemmenu.PageTray;
import com.gesaracino.cithara.ui.itemmenu.ServerActions;
import com.gesaracino.cithara.ui.section.ArtistAlbumsViews;
import com.gesaracino.cithara.ui.section.SectionViews;
import com.gesaracino.cithara.util.Constants;
import com.gesaracino.cithara.util.MusicUtil;
import com.gesaracino.cithara.util.TileSizeManager;
import com.gesaracino.cithara.viewmodel.ArtistPageViewModel;
import com.gesaracino.cithara.viewmodel.PlaybackViewModel;
import com.gesaracino.cithara.util.FavoriteRegistry;
import com.google.android.material.color.MaterialColors;
import com.google.common.util.concurrent.ListenableFuture;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

@UnstableApi
public class ArtistPageFragment extends Fragment implements ClickCallback {
    private FragmentArtistPageBinding bind;
    private MainActivity activity;
    private ArtistPageViewModel artistPageViewModel;
    /** Whether the page itself says what happened to the pull; see {@link PullBinding}. */
    private final MutableLiveData<Boolean> pageSpeaks = new MutableLiveData<>();
    private PlaybackViewModel playbackViewModel;

    private SongHorizontalAdapter songHorizontalAdapter;
    private AlbumSectionsAdapter allAlbumsAdapter;
    private AlbumCarouselAdapter appearsOnAdapter;
    private ArtistCarouselAdapter similarArtistAdapter;

    private ListenableFuture<MediaBrowser> mediaBrowserListenableFuture;

    private boolean artistRemovedHandled;

    private static final int BIO_COLLAPSED_LINES = 2;
    private boolean bioExpanded;

    private int spanCount = 2;
    private int tileSpacing = 20;

    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, ViewGroup container, Bundle savedInstanceState) {
        activity = (MainActivity) getActivity();

        bind = FragmentArtistPageBinding.inflate(inflater, container, false);
        View view = bind.getRoot();
        OfflineStatusChip.bindPage(bind.offlineStatusChip.getRoot(), this);
        artistPageViewModel = new ViewModelProvider(requireActivity()).get(ArtistPageViewModel.class);
        playbackViewModel = new ViewModelProvider(requireActivity()).get(PlaybackViewModel.class);

        Bundle args = getArguments();
        ArtistID3 artistArg = args != null ? args.getParcelable(Constants.ARTIST_OBJECT) : null;
        if (artistArg == null) {
            if (activity != null && activity.navController != null) activity.navController.navigateUp();
            return view;
        }

        TileSizeManager.getInstance().calculateTileSize( requireContext() );
        spanCount = TileSizeManager.getInstance().getTileSpanCount( requireContext() );
        tileSpacing = TileSizeManager.getInstance().getTileSpacing( requireContext() );

        init(view, artistArg);
        initAppBar();
        initArtistInfo();
        initPlayButtons();
        initTopSongsView();
        initCategorizedAlbumsView();
        initAlbumsState();
        initSimilarArtistsView();
        initExtraStates();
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
        super.onDestroyView();
        bind = null;
    }

    private void init(View view, ArtistID3 artistArg) {
        artistPageViewModel.setArtist(artistArg);
        artistPageViewModel.fetchCategorizedAlbums(getViewLifecycleOwner());

        bind.mostStreamedSongTextViewClickable.setOnClickListener(v -> {
            Bundle bundle = new Bundle();
            bundle.putString(Constants.MEDIA_BY_ARTIST, Constants.MEDIA_BY_ARTIST);
            ArtistID3 artistForNav = artistPageViewModel.getArtist();
            bundle.putParcelable(Constants.ARTIST_OBJECT, artistForNav != null ? artistForNav.strippedForNav() : null); // #688: drop heavy album lists from the nav arg
            activity.navController.navigate(R.id.action_artistPageFragment_to_songListPageFragment, bundle);
        });

        ToggleButton favoriteToggle = view.findViewById(R.id.button_favorite);
        final Boolean[] saved = {null};
        Runnable updateFavorite = () -> {
            ArtistID3 artist = artistPageViewModel.getArtist();
            if (artist != null) favoriteToggle.setChecked(com.gesaracino.cithara.library.favorites.SavedFavorite.resolve(
                    FavoriteRegistry.Kind.ARTIST, artist.getId(), saved[0], artist.getStarred() != null));
        };
        updateFavorite.run();
        com.gesaracino.cithara.library.favorites.SavedFavorite.observe(FavoriteRegistry.Kind.ARTIST, artistArg.getId())
                .observe(getViewLifecycleOwner(), value -> { saved[0] = value; updateFavorite.run(); });
        favoriteToggle.setOnClickListener(v -> {
            artistPageViewModel.setFavorite(requireContext(), !favoriteToggle.isChecked(), OfflineNotice.likeTapped(getActivity(), favoriteToggle.isChecked()));
        });

        View moreOptions = view.findViewById(R.id.button_more_options);
        moreOptions.setOnClickListener(v -> {
            Bundle bundle = new Bundle();
            ArtistID3 artistForNav = artistPageViewModel.getArtist();
            bundle.putParcelable(Constants.ARTIST_OBJECT, artistForNav != null ? artistForNav.strippedForNav() : null);
            PageTray.open(this, R.id.artistPageFragment, R.id.artistBottomSheetDialog, bundle);
        });
        // The artist's menu has the heart too: what was chosen there shows here once it closes.
        PageTray.onClosed(this, ArtistBottomSheetDialog.class, () -> {
            ArtistID3 artist = artistPageViewModel.getArtist();
            if (bind == null || artist == null) return;
            updateFavorite.run();
        });

        bind.artistPageContentLayout.post(() -> {
            if (bind == null) return;
            int peekHeight = (int) getResources().getDimension(R.dimen.bottom_sheet_behavior_peek_height);
            WindowInsetsCompat rootInsets = ViewCompat.getRootWindowInsets(
                    requireActivity().getWindow().getDecorView());
            int navBottom = rootInsets == null ? 0
                    : rootInsets.getInsets(WindowInsetsCompat.Type.systemBars()).bottom;
            bind.artistPageContentLayout.setPadding(
                    bind.artistPageContentLayout.getPaddingLeft(),
                    bind.artistPageContentLayout.getPaddingTop(),
                    bind.artistPageContentLayout.getPaddingRight(),
                    navBottom+peekHeight);
        });
    }

    private void initAppBar() {
        activity.setSupportActionBar(bind.animToolbar);
        if (activity.getSupportActionBar() != null)
            activity.getSupportActionBar().setDisplayHomeAsUpEnabled(true);

        bind.collapsingToolbar.setTitle(artistPageViewModel.getArtist().getName());
        bind.animToolbar.setNavigationOnClickListener(v -> activity.navController.navigateUp());
        bind.collapsingToolbar.setExpandedTitleColor(getResources().getColor(R.color.white, null));

        // The back arrow is white over the photo (and its scrim) and takes the text color once the
        // header has collapsed into a plain toolbar.
        int onPhoto = getResources().getColor(R.color.white, null);
        int onToolbar = MaterialColors.getColor(bind.animToolbar, com.google.android.material.R.attr.colorOnSurface);
        bind.animToolbar.setNavigationIconTint(onPhoto);
        // The connection chip: next to Back while the header is open, under the name once collapsed.
        ArtistHeaderChip.attach(bind.appbar, bind.animToolbar, bind.offlineStatusChip.getRoot());
        bind.appbar.addOnOffsetChangedListener((appBar, verticalOffset) -> {
            if (bind == null) return;
            boolean collapsed = bind.collapsingToolbar.getHeight() + verticalOffset
                    < bind.collapsingToolbar.getScrimVisibleHeightTrigger();
            int tint = collapsed ? onToolbar : onPhoto;
            bind.animToolbar.setNavigationIconTint(tint);
            ImageViewCompat.setImageTintList(bind.buttonMoreOptions, ColorStateList.valueOf(tint)); // the menu, like the arrow
        });
    }

    /** True when the active server accepts a bare artist id as the id of getCoverArt (a ServerPolicies rule). */
    static boolean isBareArtistIdCoverAllowed() {
        return isBareArtistIdCoverAllowed(new ServerProfileStore(), ActiveServer.current());
    }

    static boolean isBareArtistIdCoverAllowed(@NonNull ServerProfileStore store, @Nullable String serverId) {
        if (serverId == null || serverId.isEmpty()) return false;
        return ServerPolicies.INSTANCE.isActive(
                ServerPolicies.NAVIDROME_COVER_ART_ACCEPTS_BARE_ARTIST_ID, store.get(serverId), false);
    }

    private static boolean isBlank(@Nullable String value) {
        return value == null || value.trim().isEmpty();
    }

    /**
     * The id to request the artist's cover with: the coverArt the server returned; else the artist
     * id when {@code bareIdAllowed}; else null (no request, the placeholder shows).
     */
    @Nullable
    static String artistCoverId(@Nullable String coverArtId, @Nullable String artistId, boolean bareIdAllowed) {
        if (!isBlank(coverArtId)) return coverArtId;
        return bareIdAllowed && !isBlank(artistId) ? artistId : null;
    }

    /** The artist id to try when the request with the coverArt fails with 400; null unless {@code bareIdAllowed}. */
    @Nullable
    static String artistCoverFallbackId(@Nullable String coverArtId, @Nullable String artistId, boolean bareIdAllowed) {
        if (!bareIdAllowed || isBlank(coverArtId) || isBlank(artistId)) return null;
        return artistId.equals(coverArtId) ? null : artistId;
    }

    /**
     * The artist's backdrop, from the artist's own cover-art id: it does not wait for the artist
     * information, which needs the server, so the saved artist shows its backdrop offline (SCR-18).
     */
    private void initBackdrop() {
        if (getContext() == null || bind == null) return;

        ArtistID3 currentArtist = artistPageViewModel.getArtist();
        // getCoverArt is called only with a coverArt the server returned; the artist id
        // stands in for it only where the server accepts it (MEDIA-008). With no id at
        // all the placeholder shows and no request is made.
        boolean bareIdAllowed = isBareArtistIdCoverAllowed();
        String primaryId = artistCoverId(currentArtist.getCoverArtId(), currentArtist.getId(), bareIdAllowed);
        final String fallbackId = artistCoverFallbackId(currentArtist.getCoverArtId(), currentArtist.getId(), bareIdAllowed);

        CustomGlideRequest.Builder
                .fromPage(requireContext(), primaryId, CustomGlideRequest.ResourceType.Artist)
                .build()
                .listener(new com.bumptech.glide.request.RequestListener<Drawable>() {
                    @Override
                    public boolean onLoadFailed(@Nullable com.bumptech.glide.load.engine.GlideException e,
                                                Object model,
                                                @NonNull com.bumptech.glide.request.target.Target<Drawable> target,
                                                boolean isFirstResource) {
                        if (e != null && bind != null) {
                            if (e.getMessage() != null && e.getMessage().contains("400") && fallbackId != null) {

                                Log.d("ArtistCover", "Primary ID failed (400), trying fallback: " + fallbackId);

                                CustomGlideRequest.Builder
                                        .fromPage(requireContext(), fallbackId, CustomGlideRequest.ResourceType.Artist)
                                        .build()
                                        .into(bind.artistBackdropImageView);
                                return true;
                            }
                        }
                        return false;
                    }

                    @Override
                    public boolean onResourceReady(@NonNull Drawable resource,
                                                   @NonNull Object model,
                                                   com.bumptech.glide.request.target.Target<Drawable> target,
                                                   @NonNull com.bumptech.glide.load.DataSource dataSource,
                                                   boolean isFirstResource) {
                        return false;
                    }
                })
                .into(bind.artistBackdropImageView);
    }

    private void initArtistInfo() {
        initBackdrop();
        artistPageViewModel.getArtistInfo(artistPageViewModel.getArtist().getId()).observe(getViewLifecycleOwner(), artistInfo -> {
            // No answer yet, or a call that failed: the section follows getBiographyState().
            if (artistInfo != null) {
                if (bind != null) {
                    String normalizedBio = MusicUtil.forceReadableString(artistInfo.getBiography()).trim();
                    showBiography(normalizedBio, artistInfo.getLastFmUrl());
                }
            }
        });
    }

    /**
     * About: the biography on two lines with "More" when it does not fit, then all of it with
     * "Less" and the Last.fm link. What the section shows around it (the biography, or "No content"
     * when there is none) is the view model's state, applied by {@code initExtraStates}, so this
     * only fills it.
     */
    private void showBiography(String biography, @Nullable String lastFmUrl) {
        if (biography.isEmpty()) return;

        bioExpanded = false;
        bind.bioTextView.setText(biography);
        bind.bioTextView.setMaxLines(BIO_COLLAPSED_LINES);
        bind.bioToggleTextView.setText(R.string.artist_page_title_biography_more_button);
        bind.bioToggleTextView.setVisibility(View.GONE);
        bind.bioLastFmTextView.setVisibility(View.GONE);

        bind.bioToggleTextView.setOnClickListener(v -> {
            bioExpanded = !bioExpanded;
            applyBiographyState(lastFmUrl);
        });
        if (lastFmUrl != null) {
            bind.bioLastFmTextView.setOnClickListener(v -> {
                Intent intent = new Intent(Intent.ACTION_VIEW);
                intent.setData(Uri.parse(lastFmUrl));
                startActivity(intent);
            });
        }

        // "More" is only offered once the text is known to be cut off, which the layout tells.
        OneShotPreDrawListener.add(bind.bioTextView, () -> {
            if (bind == null) return;
            Layout layout = bind.bioTextView.getLayout();
            boolean cutOff = layout != null && layout.getLineCount() > 0
                    && layout.getEllipsisCount(layout.getLineCount() - 1) > 0;
            if (cutOff) applyBiographyState(lastFmUrl);
            else bind.bioLastFmTextView.setVisibility(lastFmUrl != null ? View.VISIBLE : View.GONE); // all of it is showing
        });
    }

    private void applyBiographyState(@Nullable String lastFmUrl) {
        if (bind == null) return;
        bind.bioTextView.setMaxLines(bioExpanded ? Integer.MAX_VALUE : BIO_COLLAPSED_LINES);
        bind.bioToggleTextView.setText(bioExpanded
                ? R.string.artist_page_bio_less
                : R.string.artist_page_title_biography_more_button);
        bind.bioToggleTextView.setVisibility(View.VISIBLE);
        bind.bioLastFmTextView.setVisibility(bioExpanded && lastFmUrl != null ? View.VISIBLE : View.GONE);
    }

    private void initPlayButtons() {
        // Play: every song of the artist, the oldest album first (ArtistPlayOrder), from the first one.
        // Each of the three says why when it cannot start (offline and nothing saved, or a failure), on the activity.
        bind.artistPagePlayButton.setOnClickListener(v ->
                ServerActions.withSongs(activity, null, artistPageViewModel::loadArtistPlayList,
                        artistPageViewModel::loadSavedArtistPlayList, songs -> {
                    if (bind == null) return;
                    MediaManager.startQueue(mediaBrowserListenableFuture, songs, 0);
                    activity.setBottomSheetInPeek(true);
                }));

        bind.artistPageShuffleButton.setOnClickListener(v ->
                ServerActions.withSongs(activity, null, ServerActions.loader(artistPageViewModel::getArtistShuffleList),
                        artistPageViewModel::loadSavedArtistShuffleList, songs -> {
                    if (bind == null) return;
                    // A shuffle is a mix: the minimum star rating setting applies (Play does not, it plays the whole list).
                    MediaManager.startQueue(mediaBrowserListenableFuture, MusicUtil.ratingFiltered(songs), 0);
                    activity.setBottomSheetInPeek(true);
                }));

        bind.artistPageMixButton.setOnClickListener(v ->
                ItemActions.instantMix(activity, null, artistPageViewModel::getArtistInstantMix, true, null));
    }

    /** The rows of Top songs; "Show all songs" opens the rest. */
    private static final int TOP_SONGS_ROWS = 5;

    private void initTopSongsView() {
        bind.mostStreamedSongRecyclerView.setLayoutManager(new LinearLayoutManager(requireContext()));

        songHorizontalAdapter = new SongHorizontalAdapter(getViewLifecycleOwner(), this, true, true, null);
        bind.mostStreamedSongRecyclerView.setAdapter(songHorizontalAdapter);
        setMediaBrowserListenableFuture();
        reapplyPlayback();

        artistPageViewModel.getArtistTopSongList()
                .observe(getViewLifecycleOwner(), songs -> {
                    if (bind == null) return;

                    // The list has no value while it loads or when the call failed, and is empty when
                    // the artist has no top songs. Whether the section shows is getTopSongsState()'s.
                    boolean any = songs != null && !songs.isEmpty();
                    if (!any) return;

                    bind.mostStreamedSongTextViewClickable.setVisibility(
                            songs.size() > TOP_SONGS_ROWS ? View.VISIBLE : View.GONE);
                    songHorizontalAdapter.setItems(
                            songs.stream().limit(TOP_SONGS_ROWS).collect(Collectors.toList()));
                    reapplyPlayback();
                });
    }

    private void initCategorizedAlbumsView() {

        bind.allAlbumsRecyclerView.setLayoutManager(new LinearLayoutManager(requireContext(), LinearLayoutManager.VERTICAL, false));
        bind.allAlbumsRecyclerView.setHasFixedSize(true);
        bind.allAlbumsRecyclerView.setNestedScrollingEnabled(false);
        allAlbumsAdapter = new AlbumSectionsAdapter(requireContext(), this);
        bind.allAlbumsRecyclerView.setAdapter(allAlbumsAdapter);
        artistPageViewModel.getMapOfAlbums().observe(getViewLifecycleOwner(), albums -> {
            // Whether the list shows is getAlbumsSectionState()'s.
            if (bind != null) {
                if (albums != null) {
                    allAlbumsAdapter.setItems(albums);
                }
            }
        });

        // Appears On
        bind.appearsOnRecyclerView.setLayoutManager(new LinearLayoutManager(requireContext(), LinearLayoutManager.HORIZONTAL, false));
        bind.appearsOnRecyclerView.setHasFixedSize(true);
        bind.appearsOnRecyclerView.setNestedScrollingEnabled(false);
        appearsOnAdapter = new AlbumCarouselAdapter(this, true); // Show artist name for Appears On
        bind.appearsOnRecyclerView.setAdapter(appearsOnAdapter);
        artistPageViewModel.getAppearsOn().observe(getViewLifecycleOwner(), albums -> {
            // Whether the list shows is getAppearsOnSectionState()'s; "See all" only with more than 5.
            if (bind != null) {
                bind.appearsOnSeeAllTextView.setVisibility(albums != null && albums.size() > 5 ? View.VISIBLE : View.GONE);
                if (albums != null) {
                    appearsOnAdapter.setItems(albums);
                    bind.appearsOnSeeAllTextView.setOnClickListener(v -> navigateToAlbumList(getString(R.string.artist_page_title_appears_on_section), albums));
                }
            }
        });
    }

    private void initAlbumsState() {
        // Each page instance may close itself once: the flag is per fragment, not per view model.
        artistRemovedHandled = false;
        artistPageViewModel.getAlbumsState().observe(getViewLifecycleOwner(), state -> {
            if (bind == null || state == null) return;

            if (state == AlbumsState.REMOVED && !artistRemovedHandled) {
                artistRemovedHandled = true;
                if (activity != null) {
                    ActionFeedback.show(activity, R.string.artist_page_removed);
                    if (activity.navController != null) activity.navController.navigateUp();
                }
            }
        });

        // Albums and Appears on follow the section rule like every section (see SectionAvailability).
        // Albums has its own title row only where the adapter's per-release titles are not shown.
        artistPageViewModel.getAlbumsSectionState().observe(getViewLifecycleOwner(), state -> {
            if (bind == null || state == null) return;
            ArtistAlbumsViews.apply(state, bind.artistPageAllAlbumsSectors, bind.artistAlbumsTitleRow,
                    bind.allAlbumsRecyclerView, bind.artistAlbumsNotice);
        });
        artistPageViewModel.getAppearsOnSectionState().observe(getViewLifecycleOwner(), state -> {
            if (bind == null || state == null) return;
            SectionViews.apply(state, bind.artistPageAppearsOnSector, bind.appearsOnRecyclerView, bind.artistAppearsOnNotice);
        });
    }

    /**
     * Top songs, More like this and About follow the section rule of every screen (see
     * SectionAvailability): never hidden for being empty, "Loading…", "Offline", "Couldn't update"
     * or "No content" in the notice. Called after the three sections asked for their content: the
     * states belong to those requests. The page's loads that failed are made again when the app is
     * back online (the view model's gate), with no message.
     */
    private void initExtraStates() {
        artistPageViewModel.getTopSongsState().observe(getViewLifecycleOwner(), state -> {
            if (bind == null || state == null) return;
            SectionViews.apply(state, bind.artistPageTopSongsSector, bind.artistTopSongsContent, bind.artistTopSongsUnavailableTextView);
        });
        artistPageViewModel.getSimilarArtistsState().observe(getViewLifecycleOwner(), state -> {
            if (bind == null || state == null) return;
            SectionViews.apply(state, bind.similarArtistSector, bind.similarArtistsRecyclerView, bind.artistSimilarArtistsUnavailableTextView);
        });
        artistPageViewModel.getBiographyState().observe(getViewLifecycleOwner(), state -> {
            if (bind == null || state == null) return;
            SectionViews.apply(state, bind.artistPageBioSector, bind.artistBioContent, bind.artistBioUnavailableTextView);
        });
        com.gesaracino.cithara.library.server.ActiveServer.serverIdLiveData().observe(getViewLifecycleOwner(), server ->
                artistPageViewModel.onServerChanges(com.gesaracino.cithara.library.LibraryGraph.getServerChangeCounter().getCounts().getValue()));
        com.gesaracino.cithara.library.LibraryGraph.getServerChangeCounter().countsLiveData().observe(getViewLifecycleOwner(), artistPageViewModel::onServerChanges);
        NetworkGraph.getOfflineMode().reconnectsLiveData().observe(getViewLifecycleOwner(), artistPageViewModel::onReconnects);
    }

    private void navigateToAlbumList(String title, List<com.gesaracino.cithara.subsonic.models.AlbumID3> albums) {
        Bundle bundle = new Bundle();
        bundle.putString(Constants.ALBUM_LIST_TITLE, title);
        // #688: strip each album's heavy nested lists so this whole list (the single
        // biggest nav argument, ~34KB) stays small in the saved-state Bundle.
        ArrayList<com.gesaracino.cithara.subsonic.models.AlbumID3> albumsForNav = new ArrayList<>(albums.size());
        for (com.gesaracino.cithara.subsonic.models.AlbumID3 albumForNav : albums) {
            albumsForNav.add(albumForNav.strippedForNav());
        }
        bundle.putParcelableArrayList(Constants.ALBUMS_OBJECT, albumsForNav);
        Navigation.findNavController(requireView()).navigate(R.id.albumListPageFragment, bundle);
    }

    private void initSimilarArtistsView() {
        bind.similarArtistsRecyclerView.setLayoutManager(new GridLayoutManager(requireContext(), spanCount));
        bind.similarArtistsRecyclerView.addItemDecoration(new GridItemDecoration(spanCount, tileSpacing, false));
        bind.similarArtistsRecyclerView.setHasFixedSize(true);

        similarArtistAdapter = new ArtistCarouselAdapter(this);
        bind.similarArtistsRecyclerView.setAdapter(similarArtistAdapter);

        artistPageViewModel.getArtistInfo(artistPageViewModel.getArtist().getId()).observe(getViewLifecycleOwner(), artist -> {
            // No answer yet, or a call that failed: the section follows getSimilarArtistsState().
            if (artist != null) {
                List<ArtistID3> artists = new ArrayList<>();

                if (artist.getSimilarArtists() != null) {
                    artists.addAll(artist.getSimilarArtists());
                }

                similarArtistAdapter.setItems(artists);
            }
        });
    }

    /**
     * Pull to refresh. The layout is around the whole page, so the gesture starts only when the
     * header is fully expanded and the page is scrolled to its top. The pull is the view model's,
     * which outlives this fragment.
     */
    private void initSwipeRefresh() {
        bind.artistPageSwipeRefresh.setScrollTargets(bind.appbar, bind.fragmentArtistPageNestedScrollView);
        PullController pull = artistPageViewModel.getPull();
        ListRetry.onTap(bind.artistPagePullRetry, R.string.search_title_artist, pull::pullByTap);
        // Observed after the sections' states, so the page says what happened over what they drew.
        artistPageViewModel.getAlbumsSectionState().observe(getViewLifecycleOwner(), state -> showSections());
        artistPageViewModel.getAppearsOnSectionState().observe(getViewLifecycleOwner(), state -> showSections());
        artistPageViewModel.getTopSongsState().observe(getViewLifecycleOwner(), state -> showSections());
        artistPageViewModel.getSimilarArtistsState().observe(getViewLifecycleOwner(), state -> showSections());
        artistPageViewModel.getBiographyState().observe(getViewLifecycleOwner(), state -> showSections());
        pull.getState().observe(getViewLifecycleOwner(), state -> showSections());
        PullBinding.bind(this, bind.artistPageSwipeRefresh, pull, false, pageSpeaks);
    }

    private void showSections() {
        if (bind == null) return;
        SectionState albums = artistPageViewModel.getAlbumsSectionState().getValue();
        SectionState appearsOn = artistPageViewModel.getAppearsOnSectionState().getValue();
        SectionState topSongs = artistPageViewModel.getTopSongsState().getValue();
        SectionState similar = artistPageViewModel.getSimilarArtistsState().getValue();
        SectionState biography = artistPageViewModel.getBiographyState().getValue();
        if (albums != null) ArtistAlbumsViews.apply(albums, bind.artistPageAllAlbumsSectors, bind.artistAlbumsTitleRow,
                bind.allAlbumsRecyclerView, bind.artistAlbumsNotice);
        if (appearsOn != null) SectionViews.apply(appearsOn, bind.artistPageAppearsOnSector, bind.appearsOnRecyclerView, bind.artistAppearsOnNotice);
        if (topSongs != null) SectionViews.apply(topSongs, bind.artistPageTopSongsSector, bind.artistTopSongsContent, bind.artistTopSongsUnavailableTextView);
        if (similar != null) SectionViews.apply(similar, bind.similarArtistSector, bind.similarArtistsRecyclerView, bind.artistSimilarArtistsUnavailableTextView);
        if (biography != null) SectionViews.apply(biography, bind.artistPageBioSector, bind.artistBioContent, bind.artistBioUnavailableTextView);
        pageSpeaks.setValue(PullPage.applySections(java.util.Arrays.asList(
                        new Pair<>(albums, bind.artistAlbumsNotice),
                        new Pair<>(appearsOn, bind.artistAppearsOnNotice),
                        new Pair<>(topSongs, bind.artistTopSongsUnavailableTextView),
                        new Pair<>(similar, bind.artistSimilarArtistsUnavailableTextView),
                        new Pair<>(biography, bind.artistBioUnavailableTextView)),
                artistPageViewModel.getPull().getState().getValue(), bind.artistPagePullNotice, bind.artistPagePullRetry));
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
        Navigation.findNavController(requireView()).navigate(R.id.artistPageFragment, bundle);
    }

    @Override
    public void onArtistLongClick(Bundle bundle) {
        Navigation.findNavController(requireView()).navigate(R.id.artistBottomSheetDialog, bundle);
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

}

