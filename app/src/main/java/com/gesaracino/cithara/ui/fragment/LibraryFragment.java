package com.gesaracino.cithara.ui.fragment;

import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;
import androidx.fragment.app.FragmentManager;
import androidx.lifecycle.LifecycleOwner;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.Observer;
import androidx.lifecycle.ViewModelProvider;
import androidx.media3.common.util.UnstableApi;
import androidx.navigation.Navigation;

import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout;

import com.gesaracino.cithara.R;
import com.gesaracino.cithara.core.network.NetworkGraph;
import com.gesaracino.cithara.databinding.FragmentLibraryBinding;
import com.gesaracino.cithara.helper.recyclerview.CustomLinearSnapHelper;
import com.gesaracino.cithara.interfaces.ClickCallback;
import com.gesaracino.cithara.ui.feedback.RefreshFeedback;
import com.gesaracino.cithara.interfaces.ScrollToTop;
import com.gesaracino.cithara.navigation.NavigationController;
import com.gesaracino.cithara.navigation.TabReselect;
import com.gesaracino.cithara.subsonic.models.Child;
import com.gesaracino.cithara.ui.activity.MainActivity;
import com.gesaracino.cithara.ui.adapter.AlbumAdapter;
import com.gesaracino.cithara.ui.adapter.ArtistAdapter;
import com.gesaracino.cithara.ui.adapter.GenreAdapter;
import com.gesaracino.cithara.ui.adapter.MusicFolderAdapter;
import com.gesaracino.cithara.ui.adapter.PlaylistHorizontalAdapter;
import com.gesaracino.cithara.ui.section.SectionHeaders;
import com.gesaracino.cithara.ui.section.SectionViews;
import com.gesaracino.cithara.util.Constants;
import com.gesaracino.cithara.util.MusicFolderChoice;
import com.gesaracino.cithara.util.Preferences;
import com.gesaracino.cithara.viewmodel.LibraryViewModel;
import com.gesaracino.cithara.viewmodel.MainViewModel;
import com.google.android.material.appbar.MaterialToolbar;

import java.util.List;
import java.util.Objects;

@UnstableApi
public class LibraryFragment extends Fragment implements ClickCallback, ScrollToTop {
    private static final String TAG = "LibraryFragment";

    private FragmentLibraryBinding bind;
    private MainActivity activity;
    private NavigationController navigationController;
    private LibraryViewModel libraryViewModel;
    private MainViewModel mainViewModel;

    private MusicFolderAdapter musicFolderAdapter;
    private AlbumAdapter albumAdapter;
    private ArtistAdapter artistAdapter;
    private GenreAdapter genreAdapter;
    private PlaylistHorizontalAdapter playlistHorizontalAdapter;

    private MaterialToolbar materialToolbar;

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container, @Nullable Bundle savedInstanceState) {
        activity = (MainActivity) getActivity();
        navigationController = activity.getNavigationController();

        bind = FragmentLibraryBinding.inflate(inflater, container, false);
        View view = bind.getRoot();
        libraryViewModel = new ViewModelProvider(requireActivity()).get(LibraryViewModel.class);
        mainViewModel = new ViewModelProvider(requireActivity()).get(MainViewModel.class);

        init();

        return view;
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);

        initAppBar();
        initMusicFolderView();
        initAlbumView();
        initArtistView();
        initGenreView();
        initPlaylistView();
        initSwipeToRefresh();
        initMusicFolderChangeListener();
        initOfflineModeListener();
    }

    // The sections follow the offline mode by themselves; this only lets the view model reload the
    // sections that failed while offline once the app is back online.
    private void initOfflineModeListener() {
        NetworkGraph.getOfflineMode().reconnectsLiveData().observe(getViewLifecycleOwner(), reconnects ->
                libraryViewModel.onReconnects(getViewLifecycleOwner(), reconnects));
    }

    private void initMusicFolderChangeListener() {
        mainViewModel.getActiveMusicFolderId().observe(getViewLifecycleOwner(), musicFolderId ->
                libraryViewModel.reloadIfMusicFolderChanged(getViewLifecycleOwner()));
    }

    @Override
    public void onStart() {
        super.onStart();
        activity.toggleBottomNavigationBarVisibilityOnOrientationChange();
    }

    @Override
    public void onDestroyView() {
        super.onDestroyView();
        bind = null;
    }

    private void init() {
        // The see all buttons have no text: each is named after its section.
        SectionHeaders.labelSeeAll(bind.albumCatalogueTextViewClickable, bind.albumTitle);
        SectionHeaders.labelSeeAll(bind.artistCatalogueTextViewClickable, bind.artistTitle);
        SectionHeaders.labelSeeAll(bind.genreCatalogueTextViewClickable, bind.genreTitle);
        SectionHeaders.labelSeeAll(bind.playlistCatalogueTextViewClickable, bind.playlistTitle);

        bind.albumCatalogueTextViewClickable.setOnClickListener(v -> activity.navController.navigate(R.id.action_libraryFragment_to_albumCatalogueFragment));
        bind.artistCatalogueTextViewClickable.setOnClickListener(v -> activity.navController.navigate(R.id.action_libraryFragment_to_artistCatalogueFragment));
        bind.genreCatalogueTextViewClickable.setOnClickListener(v -> activity.navController.navigate(R.id.action_libraryFragment_to_genreCatalogueFragment));
        bind.playlistCatalogueTextViewClickable.setOnClickListener(v -> {
            Bundle bundle = new Bundle();
            bundle.putString(Constants.PLAYLIST_ALL, Constants.PLAYLIST_ALL);
            activity.navController.navigate(R.id.action_libraryFragment_to_playlistCatalogueFragment, bundle);
        });
    }

    private void initAppBar() {
        materialToolbar = bind.getRoot().findViewById(R.id.toolbar);

        activity.setSupportActionBar(materialToolbar);
        navigationController.setHamburgerMenuForLandscape(activity, materialToolbar);

        Objects.requireNonNull(materialToolbar.getOverflowIcon()).setTint(requireContext().getResources().getColor(R.color.titleTextColor, null));
    }

    private void initMusicFolderView() {
        if (!Preferences.isMusicDirectorySectionVisible()) {
            bind.libraryMusicFolderSector.setVisibility(View.GONE);
            return;
        }

        bind.musicFolderRecyclerView.setLayoutManager(new LinearLayoutManager(requireContext()));
        bind.musicFolderRecyclerView.setHasFixedSize(true);

        musicFolderAdapter = new MusicFolderAdapter(this);
        bind.musicFolderRecyclerView.setAdapter(musicFolderAdapter);
        libraryViewModel.getMusicFolders(getViewLifecycleOwner()).observe(getViewLifecycleOwner(), musicFolders -> {
            // A choice whose library is gone is dropped here too, not only in Settings.
            MusicFolderChoice.reconcile(musicFolders, () -> mainViewModel.setActiveMusicFolderId(null));
            if (musicFolders != null) musicFolderAdapter.setItems(musicFolders);
        });
        libraryViewModel.getMusicFolderState().observe(getViewLifecycleOwner(), state -> {
            if (bind != null)
                SectionViews.apply(state, bind.libraryMusicFolderSector, bind.musicFolderRecyclerView, bind.musicFolderNotice);
        });
    }

    private void initAlbumView() {
        bind.albumRecyclerView.setLayoutManager(new LinearLayoutManager(requireContext(), LinearLayoutManager.HORIZONTAL, false));
        bind.albumRecyclerView.setHasFixedSize(true);

        albumAdapter = new AlbumAdapter(this);
        bind.albumRecyclerView.setAdapter(albumAdapter);
        libraryViewModel.getAlbumSample(getViewLifecycleOwner()).observe(getViewLifecycleOwner(), albums -> {
            if (albums != null) albumAdapter.setItems(albums);
        });
        libraryViewModel.getAlbumState().observe(getViewLifecycleOwner(), state -> {
            if (bind != null)
                SectionViews.apply(state, bind.libraryAlbumSector, bind.albumRecyclerView, bind.albumNotice);
        });

        CustomLinearSnapHelper albumSnapHelper = new CustomLinearSnapHelper();
        albumSnapHelper.attachToRecyclerView(bind.albumRecyclerView);
    }

    private void initArtistView() {
        bind.artistRecyclerView.setLayoutManager(new LinearLayoutManager(requireContext(), LinearLayoutManager.HORIZONTAL, false));
        bind.artistRecyclerView.setHasFixedSize(true);

        artistAdapter = new ArtistAdapter(this, false);
        bind.artistRecyclerView.setAdapter(artistAdapter);
        libraryViewModel.getArtistSample(getViewLifecycleOwner()).observe(getViewLifecycleOwner(), artists -> {
            if (artists != null) artistAdapter.setItems(artists);
        });
        libraryViewModel.getArtistState().observe(getViewLifecycleOwner(), state -> {
            if (bind != null)
                SectionViews.apply(state, bind.libraryArtistSector, bind.artistRecyclerView, bind.artistNotice);
        });

        CustomLinearSnapHelper artistSnapHelper = new CustomLinearSnapHelper();
        artistSnapHelper.attachToRecyclerView(bind.artistRecyclerView);
    }

    private void initGenreView() {
        bind.genreRecyclerView.setLayoutManager(new GridLayoutManager(requireContext(), 3, GridLayoutManager.HORIZONTAL, false));
        bind.genreRecyclerView.setHasFixedSize(true);

        genreAdapter = new GenreAdapter(this);
        bind.genreRecyclerView.setAdapter(genreAdapter);

        libraryViewModel.getGenreSample(getViewLifecycleOwner()).observe(getViewLifecycleOwner(), genres -> {
            if (genres != null) genreAdapter.setItems(genres);
        });
        libraryViewModel.getGenreState().observe(getViewLifecycleOwner(), state -> {
            if (bind != null)
                SectionViews.apply(state, bind.libraryGenresSector, bind.genreRecyclerView, bind.genreNotice);
        });

        CustomLinearSnapHelper genreSnapHelper = new CustomLinearSnapHelper();
        genreSnapHelper.attachToRecyclerView(bind.genreRecyclerView);
    }

    private void initPlaylistView() {
        bind.playlistRecyclerView.setLayoutManager(new LinearLayoutManager(requireContext()));
        bind.playlistRecyclerView.setHasFixedSize(true);

        playlistHorizontalAdapter = new PlaylistHorizontalAdapter(this);
        bind.playlistRecyclerView.setAdapter(playlistHorizontalAdapter);
        libraryViewModel.getPlaylistSample(getViewLifecycleOwner()).observe(getViewLifecycleOwner(), playlists -> {
            if (playlists != null) playlistHorizontalAdapter.setItems(playlists);
        });
        libraryViewModel.getPlaylistState().observe(getViewLifecycleOwner(), state -> {
            if (bind != null)
                SectionViews.apply(state, bind.libraryPlaylistSector, bind.playlistRecyclerView, bind.playlistNotice);
        });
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

    @Override
    public void onGenreClick(Bundle bundle) {
        Navigation.findNavController(requireView()).navigate(R.id.songListPageFragment, bundle);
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
    public void onMusicFolderClick(Bundle bundle) {
        Navigation.findNavController(requireView()).navigate(R.id.indexFragment, bundle);
    }

    public void initSwipeToRefresh() {
        // The spinner stays until the pull's one result arrives; that result says what happened.
        bind.swipeLibraryToRefresh.setOnRefreshListener(() -> {
            MainActivity host = activity;
            libraryViewModel.refreshAll(getViewLifecycleOwner(), result -> {
                // The user may have left the screen meanwhile: then only the message is left.
                if (bind != null) bind.swipeLibraryToRefresh.setRefreshing(false);
                RefreshFeedback.report(host, result);
            });
        });
    }

    @Override
    public void scrollToTop() {
        if (bind == null) return;
        bind.fragmentLibraryNestedScrollView.smoothScrollTo(0, 0);
        TabReselect.expandAppBar(bind.getRoot());
    }
}
