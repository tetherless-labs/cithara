package com.gesaracino.cithara.ui.fragment;

import android.content.ComponentName;
import android.content.Context;
import android.os.Bundle;
import android.provider.MediaStore;
import android.util.Log;
import android.view.LayoutInflater;
import android.view.Menu;
import android.view.MenuInflater;
import android.view.MenuItem;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.SearchView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.fragment.app.Fragment;
import androidx.lifecycle.MutableLiveData;
import com.gesaracino.cithara.ui.section.ListRetry;
import com.gesaracino.cithara.viewmodel.PullController;
import com.gesaracino.cithara.viewmodel.PullState;
import com.gesaracino.cithara.ui.offline.OfflineStatusChip;
import com.gesaracino.cithara.ui.offline.TopBarStatusChip;
import androidx.lifecycle.ViewModelProvider;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.session.MediaBrowser;
import androidx.media3.session.SessionToken;
import androidx.navigation.Navigation;
import androidx.recyclerview.widget.LinearLayoutManager;

import com.bumptech.glide.load.resource.bitmap.GranularRoundedCorners;
import com.gesaracino.cithara.R;
import com.gesaracino.cithara.core.network.NetworkGraph;
import com.gesaracino.cithara.databinding.FragmentPlaylistPageBinding;
import com.gesaracino.cithara.glide.CustomGlideRequest;
import com.gesaracino.cithara.interfaces.ClickCallback;
import com.gesaracino.cithara.repository.PlaylistWriteAccess;
import com.gesaracino.cithara.service.MediaManager;
import com.gesaracino.cithara.subsonic.models.Child;
import com.gesaracino.cithara.subsonic.models.Playlist;
import com.gesaracino.cithara.service.MediaService;
import com.gesaracino.cithara.ui.activity.MainActivity;
import com.gesaracino.cithara.ui.feedback.ActionFeedback;
import com.gesaracino.cithara.ui.adapter.SongHorizontalAdapter;
import com.gesaracino.cithara.ui.fragment.bottomsheetdialog.PlaylistRowBottomSheetDialog;
import com.gesaracino.cithara.ui.itemmenu.PageTray;
import com.gesaracino.cithara.ui.section.ScreenViews;
import com.gesaracino.cithara.ui.section.ScrolledPageTitle;
import com.gesaracino.cithara.ui.section.SectionState;
import com.gesaracino.cithara.util.Constants;
import com.gesaracino.cithara.util.DownloadUtil;
import com.gesaracino.cithara.util.MusicUtil;
import com.gesaracino.cithara.viewmodel.PlaybackViewModel;
import com.gesaracino.cithara.viewmodel.PlaylistPageViewModel;
import com.gesaracino.cithara.ui.dialog.PlaylistEditorDialog;
import com.google.common.util.concurrent.ListenableFuture;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.stream.Collectors;

import kotlin.collections.ArrayDeque;

@UnstableApi
public class PlaylistPageFragment extends Fragment implements ClickCallback {
    private FragmentPlaylistPageBinding bind;
    private MainActivity activity;
    private PlaylistPageViewModel playlistPageViewModel;
    /** Whether the page itself says what happened to the pull; see {@link PullBinding}. */
    private final MutableLiveData<Boolean> pageSpeaks = new MutableLiveData<>();
    private PlaybackViewModel playbackViewModel;

    private SongHorizontalAdapter songHorizontalAdapter;
    private ScrolledPageTitle pageTitle;
    private TopBarStatusChip.Controller chipBar;
    private androidx.appcompat.app.AlertDialog playlistMissingDialog;

    private ListenableFuture<MediaBrowser> mediaBrowserListenableFuture;

    private boolean conflictResolutionInFlight;
    // The confirmation before the waiting edits make the playlist public; it goes with the view.
    private androidx.appcompat.app.AlertDialog publishDialog;
    private boolean publishNameRead;
    // What the card was last drawn from.
    private com.gesaracino.cithara.library.playlist.PlaylistPendingState pendingState;
    private boolean keptSynced;
    private List<String> lastSyncedIds;

    // The saved songs the page showed while the server had not answered: a kept playlist does not
    // download because of them alone, only once the load ended without an answer (an answer brings
    // its own list).
    private List<Child> savedWaitingForSync;

    @Override
    public void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setHasOptionsMenu(true);
    }

    @Override
    public void onCreateOptionsMenu(@NonNull Menu menu, @NonNull MenuInflater inflater) {
        inflater.inflate(R.menu.playlist_page_menu, menu);

        MenuItem searchItem = menu.findItem(R.id.action_search);

        SearchView searchView = (SearchView) searchItem.getActionView();
        searchView.setImeOptions(EditorInfo.IME_ACTION_DONE);
        searchView.setOnQueryTextListener(new SearchView.OnQueryTextListener() {
            @Override
            public boolean onQueryTextSubmit(String query) {
                searchView.clearFocus();
                return false;
            }

            @Override
            public boolean onQueryTextChange(String newText) {
                songHorizontalAdapter.getFilter().filter(newText);
                return false;
            }
        });

        searchView.setPadding(-32, 0, 0, 0);
    }

    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, ViewGroup container, Bundle savedInstanceState) {
        activity = (MainActivity) getActivity();

        bind = FragmentPlaylistPageBinding.inflate(inflater, container, false);
        View view = bind.getRoot();
        OfflineStatusChip.bindPage(bind.offlineStatusChip.getRoot(), this);
        playlistPageViewModel = new ViewModelProvider(requireActivity()).get(PlaylistPageViewModel.class);
        playbackViewModel = new ViewModelProvider(requireActivity()).get(PlaybackViewModel.class);

        Bundle args = getArguments();
        Playlist playlistArg = args != null ? args.getParcelable(Constants.PLAYLIST_OBJECT) : null;
        if (playlistArg == null) {
            if (activity != null && activity.navController != null) activity.navController.navigateUp();
            return view;
        }

        init(playlistArg, savedInstanceState == null);
        initAppBar();
        initReadOnlyNote();
        initPendingChanges(playlistArg);
        initMusicButton();
        initBackCover();
        initSongsView();
        initSwipeRefresh();
        initKeepSynced();

        activity.getSupportFragmentManager().setFragmentResultListener(PlaylistEditorDialog.REQUEST_KEY, getViewLifecycleOwner(), (requestKey, result) -> {
            String name = result.getString(PlaylistEditorDialog.KEY_PLAYLIST_NAME);
            if (name != null && playlistArg.getId().equals(result.getString(PlaylistEditorDialog.KEY_PLAYLIST_ID)) && playlistPageViewModel.getPlaylist() != null) {
                playlistPageViewModel.getPlaylist().setName(name);
                if (bind != null) {
                    pageTitle.setName(name);
                    bind.playlistNameLabel.setText(name);
                }
            }
        });

        activity.getSupportFragmentManager().setFragmentResultListener(PlaylistRowBottomSheetDialog.DELETED_REQUEST_KEY, getViewLifecycleOwner(), (requestKey, result) -> {
            if (playlistArg.getId().equals(result.getString(PlaylistRowBottomSheetDialog.KEY_PLAYLIST_ID))) closeDeletedPage();
        });

        playlistPageViewModel.getPlaylistMissingEvent().observe(getViewLifecycleOwner(), isMissing -> {
            // One dialog at a time. The event is raised again by a fetch landing after a
            // rotation rebuilt this view, and a second dialog's OK would navigate up twice.
            if (isMissing && getContext() != null && (playlistMissingDialog == null || !playlistMissingDialog.isShowing())) {
                playlistMissingDialog = new androidx.appcompat.app.AlertDialog.Builder(getContext())
                    .setTitle(R.string.playlist_error_not_found_title)
                    .setMessage(R.string.playlist_error_not_found_message)
                    .setPositiveButton(android.R.string.ok, (dialog, which) -> {
                        playlistPageViewModel.clearPlaylistMissingEvent();
                        ActionFeedback.show(activity, R.string.playlist_error_not_found_toast);
                        if (activity != null && activity.navController != null) activity.navController.navigateUp();
                    })
                    .setCancelable(false)
                    .show();
            }
        });

        return view;
    }

    @Override
    public void onStart() {
        super.onStart();

        initializeMediaBrowser();

        MediaManager.registerPlaybackObserver(mediaBrowserListenableFuture, playbackViewModel);
        observePlayback();
    }

    @Override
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
        if (playlistMissingDialog != null && playlistMissingDialog.isShowing()) playlistMissingDialog.dismiss();
        playlistMissingDialog = null;
        // Left open it would outlive the view: it goes as a Cancel, so a rotation stores nothing.
        if (publishDialog != null && publishDialog.isShowing()) publishDialog.dismiss();
        publishDialog = null;
        // The instance outlives its view on the back stack, and this belongs to the view.
        lastSyncedIds = null;
        bind = null;
    }

    // The ⋮ opens the playlist's menu, the same sheet as from a playlist's ⋮ in a list. What it changes
    // comes back here on its own: a new name through PlaylistEditorDialog's result, Keep synced through
    // the flag this page observes, and a deletion through DELETED_REQUEST_KEY, which closes the page.
    @Override
    public boolean onOptionsItemSelected(@NonNull MenuItem item) {
        if (item.getItemId() == R.id.action_more_options) {
            Playlist playlist = playlistPageViewModel.getPlaylist();
            if (playlist == null) return true;

            Bundle bundle = new Bundle();
            bundle.putParcelable(Constants.PLAYLIST_OBJECT, playlist);
            PageTray.open(this, R.id.playlistPageFragment, R.id.playlistRowBottomSheetDialog, bundle);
            return true;
        }

        return false;
    }

    // The answer can land after the user left or the view was rebuilt, then there is no page to close.
    private void closeDeletedPage() {
        if (!isAdded() || getView() == null || bind == null || activity == null || activity.navController == null) return;
        try {
            activity.navController.popBackStack(R.id.playlistPageFragment, true);
        } catch (IllegalStateException ignored) {
            // The fragment manager has no state to pop, the playlist is gone either way.
        }
    }

    private void init(Playlist playlist, boolean freshOpen) {
        playlistPageViewModel.setPlaylist(playlist, freshOpen);
        playlistPageViewModel.updateLastPlayed(playlist.getId());
    }

    private void initPendingChanges(Playlist playlist) {
        // From the view model, which saw the edit that was waiting when the page was closed: its end is one to read after.
        final boolean[] hadTracks = {playlistPageViewModel.hasPendingTracks()};
        final String[] resolvedId = {playlist.getId()};
        com.gesaracino.cithara.library.playlist.PlaylistMetadataBridge.observe(playlist.getId()).observe(getViewLifecycleOwner(), state -> {
            if (bind == null) return;
            if (state != null && !resolvedId[0].equals(state.getResolvedId())) {
                resolvedId[0] = state.getResolvedId();
                playlistPageViewModel.refreshSongs();
            }
            playlistPageViewModel.setPendingMetadata(state != null ? state.getName() : null, state != null && state.getMetadata(), state != null ? state.getMetadataRevision() : null);
            boolean tracks = state != null && state.getTracks();
            playlistPageViewModel.setPendingTracks(state != null ? state.getProjectedTracks() : null, tracks, state != null ? state.getTracksRevision() : null);
            if (hadTracks[0] && !tracks) playlistPageViewModel.refreshSongs();
            hadTracks[0] = tracks;
            if ((state == null || !state.getMetadata() || state.getName() == null) && playlistPageViewModel.getPlaylist() != null) {
                pageTitle.setName(playlistPageViewModel.getPlaylist().getName());
                bind.playlistNameLabel.setText(playlistPageViewModel.getPlaylist().getName());
            }
            if (state != null && state.getMetadata() && state.getName() != null) {
                pageTitle.setName(state.getName());
                bind.playlistNameLabel.setText(state.getName());
            }
            pendingState = state;
            renderPendingChanges(playlist, state);
        });
    }

    private void renderPendingChanges(Playlist playlist, com.gesaracino.cithara.library.playlist.PlaylistPendingState state) {
        bind.playlistConflictCard.setVisibility(View.GONE);
        com.gesaracino.cithara.library.playlist.PlaylistConflictRef head = state != null ? state.getConflict() : null;
        boolean review = head != null && "review".equals(head.getState());
        if (state == null || (!state.getMetadata() && !state.getTracks() && !state.getCreate() && !state.getDelete() && !state.getNeedsAttention())) {
            bind.playlistPendingLabel.setVisibility(View.GONE);
            return;
        }
        com.gesaracino.cithara.library.playlist.PlaylistConflictRef conflict = state.getConflict();
        boolean attention = state.getNeedsAttention();
        boolean visiblePending = state.getMetadata() || state.getTracks() || state.getCreate() || state.getDelete();
        bind.playlistPendingLabel.setVisibility(!attention || (review && visiblePending) ? View.VISIBLE : View.GONE);
        if (attention) {
            PlaylistChangesCard.Text card = PlaylistChangesCard.textFor(state, review);
            com.gesaracino.cithara.ui.feedback.ActionMessageCard.Action primary = cardAction(card.getPrimary(), playlist, conflict, card.getDeleting());
            com.gesaracino.cithara.ui.feedback.ActionMessageCard.Action secondary = cardAction(card.getSecondary(), playlist, conflict, card.getDeleting());
            com.gesaracino.cithara.ui.feedback.ActionMessageCard.Action tertiary = cardAction(card.getTertiary(), playlist, conflict, card.getDeleting());
            bind.playlistConflictCard.bind(getString(card.getTitle()), PlaylistChangesCard.message(getResources(), card), primary, secondary, tertiary, card.getQuestion() != null);
        }
        if (visiblePending && (!attention || review)) {
            bind.playlistPendingLabel.setText(state.getCreate() && state.getDelete() ? R.string.playlist_create_delete_pending :
                state.getDelete() ? R.string.playlist_delete_pending : state.getCreate() ? R.string.playlist_create_pending :
                state.getMetadata() && state.getTracks() ? R.string.playlist_metadata_tracks_pending :
                state.getTracks() ? R.string.playlist_tracks_pending : R.string.playlist_metadata_pending);
        }
    }

    /** The card's button for [button], or null when there is none. */
    @Nullable
    private com.gesaracino.cithara.ui.feedback.ActionMessageCard.Action cardAction(PlaylistChangesCard.Button button, Playlist playlist,
                                                                                    com.gesaracino.cithara.library.playlist.PlaylistConflictRef conflict, boolean deleting) {
        switch (button) {
            case REVIEW_CANDIDATES:
                return new com.gesaracino.cithara.ui.feedback.ActionMessageCard.Action(getString(R.string.playlist_candidates_title), () -> reviewCreateCandidates(playlist.getId(), conflict, deleting));
            case USE_SERVER_VERSION:
                return new com.gesaracino.cithara.ui.feedback.ActionMessageCard.Action(getString(R.string.playlist_conflict_server), () -> resolvePlaylistConflict(playlist.getId(), conflict, false));
            case APPLY_MY_EDIT:
                return new com.gesaracino.cithara.ui.feedback.ActionMessageCard.Action(getString(R.string.playlist_conflict_apply), () -> resolvePlaylistConflict(playlist.getId(), conflict, true));
            case DISCARD_CHANGES:
                return new com.gesaracino.cithara.ui.feedback.ActionMessageCard.Action(getString(R.string.playlist_discard_changes), () -> discardMissingPlaylistChanges(playlist.getId(), conflict));
            case APPLY_AND_MAKE_PRIVATE:
                return new com.gesaracino.cithara.ui.feedback.ActionMessageCard.Action(getString(R.string.playlist_visibility_apply_private), () -> storeVisibilityChoice(playlist, conflict, false));
            case APPLY_AND_MAKE_PUBLIC:
                return new com.gesaracino.cithara.ui.feedback.ActionMessageCard.Action(getString(R.string.playlist_visibility_apply_public), () -> applyAndMakePublic(playlist, conflict));
            case SIGN_IN_AGAIN:
                return new com.gesaracino.cithara.ui.feedback.ActionMessageCard.Action(getString(R.string.offline_sheet_sign_in_again), () -> com.gesaracino.cithara.ui.offline.SignInAgain.open(requireActivity()));
            default:
                return null;
        }
    }

    /**
     * A playlist that was not shown as public is made public only after a confirmation, which answers for the card it
     * was opened from (BS-000-740).
     */
    private void applyAndMakePublic(Playlist playlist, com.gesaracino.cithara.library.playlist.PlaylistConflictRef conflict) {
        if (Boolean.TRUE.equals(conflict.getQuestion().getShown())) {
            storeVisibilityChoice(playlist, conflict, true);
            return;
        }
        if (publishNameRead || publishDialog != null && publishDialog.isShowing()) return;
        // Named as it is called now, by what the phone holds: the label can still show an earlier name.
        publishNameRead = true;
        FragmentPlaylistPageBinding opened = bind;
        com.gesaracino.cithara.library.playlist.PlaylistMetadataBridge.currentName(pendingState.getResolvedId(), conflict, name -> {
            publishNameRead = false;
            if (bind != opened) return;
            publishDialog = PlaylistPublishConfirmation.show(requireContext(), name != null ? name : bind.playlistNameLabel.getText(),
                    () -> storeVisibilityChoice(playlist, conflict, true));
        });
    }

    /** Stored on the phone, without a request. When what waits is no longer what the card showed, the card is drawn again. */
    private void storeVisibilityChoice(Playlist playlist, com.gesaracino.cithara.library.playlist.PlaylistConflictRef conflict, boolean makePublic) {
        if (conflictResolutionInFlight) return;
        conflictResolutionInFlight = true;
        com.gesaracino.cithara.library.playlist.PlaylistMetadataBridge.chooseVisibility(playlist.getId(), conflict, makePublic, stored -> {
            conflictResolutionInFlight = false;
            if (!stored && bind != null) renderPendingChanges(playlist, pendingState);
        });
    }

    private void reviewCreateCandidates(String id, com.gesaracino.cithara.library.playlist.PlaylistConflictRef conflict, boolean deleting) {
        com.gesaracino.cithara.library.playlist.PlaylistMetadataBridge.createCandidates(id, conflict, candidates -> {
            if (!isAdded() || getView() == null) return;
            if (candidates == null) { ActionFeedback.show(getActivity(), R.string.playlist_candidates_unavailable); return; }
            if (candidates.isEmpty()) { ActionFeedback.show(getActivity(), R.string.playlist_candidates_empty); return; }
            String[] labels = new String[candidates.size()];
            for (int i = 0; i < candidates.size(); i++) {
                Playlist candidate = candidates.get(i);
                labels[i] = getString(R.string.playlist_candidate_label, candidate.getName(),
                        candidate.getOwner() == null ? getString(R.string.playlist_candidate_unknown_owner) : candidate.getOwner(),
                        candidate.getSongCount(), candidate.getId());
            }
            new com.google.android.material.dialog.MaterialAlertDialogBuilder(requireContext())
                    .setTitle(R.string.playlist_candidates_title)
                    .setItems(labels, (dialog, selected) -> confirmCreateCandidate(id, conflict, candidates.get(selected), deleting))
                    .setNegativeButton(android.R.string.cancel, null)
                    .show();
        });
    }

    private void confirmCreateCandidate(String id, com.gesaracino.cithara.library.playlist.PlaylistConflictRef conflict, Playlist candidate, boolean deleting) {
        new com.google.android.material.dialog.MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.playlist_candidate_confirm_title)
                .setMessage(getString(deleting ? R.string.playlist_candidate_confirm_delete : R.string.playlist_candidate_confirm_message, candidate.getName()))
                .setPositiveButton(R.string.playlist_candidate_adopt, (dialog, which) ->
                        com.gesaracino.cithara.library.playlist.PlaylistMetadataBridge.adoptCreateCandidate(id, conflict, candidate.getId(), deleting, success -> {
                            if (!isAdded() || getView() == null) return;
                            if (!success) ActionFeedback.show(getActivity(), R.string.playlist_conflict_resolution_failed);
                            else ActionFeedback.show(getActivity(), R.string.playlist_candidate_linked);
                        }))
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void resolvePlaylistConflict(String id, com.gesaracino.cithara.library.playlist.PlaylistConflictRef conflict, boolean applyMine) {
        if (conflictResolutionInFlight) return;
        conflictResolutionInFlight = true;
        int pageGeneration = playlistPageViewModel.getPageGeneration();
        long trackGeneration = playlistPageViewModel.getTrackEditGeneration();
        long metadataGeneration = playlistPageViewModel.getMetadataEditGeneration();
        com.gesaracino.cithara.library.playlist.PlaylistMetadataBridge.resolve(id, conflict, applyMine, (success, snapshot) -> {
            conflictResolutionInFlight = false;
            if (!isAdded()) return;
            if (!success) ActionFeedback.show(getActivity(), R.string.playlist_conflict_resolution_failed);
            else if (snapshot != null && snapshot.getGone()) {
                // The fresh read said the server no longer has the playlist: it was removed with its changes.
                ActionFeedback.show(getActivity(), R.string.playlist_error_not_found_toast);
                closeDeletedPage();
            }
            else if (applyMine) ActionFeedback.show(getActivity(), R.string.playlist_metadata_pending);
            else {
                playlistPageViewModel.showResolvedServerVersion(id, snapshot, trackGeneration, metadataGeneration, pageGeneration);
                if (bind != null && playlistPageViewModel.getPlaylist() != null) {
                    pageTitle.setName(playlistPageViewModel.getPlaylist().getName());
                    bind.playlistNameLabel.setText(playlistPageViewModel.getPlaylist().getName());
                }
            }
        });
    }

    /** "Discard changes" on the deleted-on-server card: the queued changes and the playlist go, and the page closes. */
    private void discardMissingPlaylistChanges(String id, com.gesaracino.cithara.library.playlist.PlaylistConflictRef conflict) {
        com.gesaracino.cithara.library.playlist.PlaylistMetadataBridge.discardMissing(id, conflict, success -> {
            if (!isAdded()) return;
            if (!success) {
                ActionFeedback.show(getActivity(), R.string.playlist_conflict_resolution_failed);
                return;
            }
            ActionFeedback.show(getActivity(), R.string.playlist_changes_discarded);
            closeDeletedPage();
        });
    }

    private void initKeepSynced() {
        keptSynced = false;
        savedWaitingForSync = null;
        playlistPageViewModel.isKeptSynced().observe(getViewLifecycleOwner(), kept -> {
            keptSynced = Boolean.TRUE.equals(kept);
            List<Child> songs = playlistPageViewModel.songs().getValue();
            if (keptSynced && songs != null && !playlistPageViewModel.isShowingSavedCopy()) {
                syncIfChanged(songs);
            }
        });
    }

    // The list is posted more than once per open, the same tracks in the same order do not earn a second pass.
    private void syncIfChanged(List<Child> songs) {
        if (songs == null) return;
        List<String> ids = songs.stream().map(Child::getId).collect(Collectors.toList());
        if (ids.equals(lastSyncedIds)) return;
        lastSyncedIds = ids;
        downloadMissing(songs);
    }

    // A kept playlist's page fetches the songs it changed: a toast, and silence when nothing is missing.
    // Download and Keep synced themselves are in the playlist's menu (PlaylistRowBottomSheetDialog).
    private void downloadMissing(List<Child> songs) {
        if (songs == null || bind == null) return;

        lastSyncedIds = songs.stream().map(Child::getId).collect(Collectors.toList());
        // Automatic sync, not a tap: no unlock dialog. DownloadUtil refuses silently while locked.
        Playlist playlist = playlistPageViewModel.getPlaylist();
        DownloadUtil.downloadMissing(requireContext(), songs, playlist.getId(), playlist.getName(), missing -> {
            Context context = getContext();
            if (context == null || missing <= 0) return;
            Toast.makeText(context, getResources().getQuantityString(R.plurals.playlist_sync_downloading, missing, missing), Toast.LENGTH_SHORT).show();
        });
    }

    private void initAppBar() {
        activity.setSupportActionBar(bind.animToolbar);

        if (activity.getSupportActionBar() != null) {
            activity.getSupportActionBar().setDisplayHomeAsUpEnabled(true);
            activity.getSupportActionBar().setDisplayShowHomeEnabled(true);
        }

        // The name is the big title under the cover; the bar shows it only once that has scrolled away.
        pageTitle = new ScrolledPageTitle(bind.animToolbar, bind.playlistNameLabel);
        // The connection chip sits in the title's slot while the bar has no title and no search is open (the helper
        // sees an open search field itself), under it otherwise.
        chipBar = TopBarStatusChip.attachScrolled(bind.animToolbar, bind.offlineStatusChip.getRoot());
        pageTitle.setOnNameInBarChanged(chipBar::setNameInBar);
        pageTitle.setName(playlistPageViewModel.getPlaylist().getName());
        bind.appBarLayout.addOnOffsetChangedListener((appBar, offset) -> pageTitle.setScrolled(-offset));
        if (bind.playlistInfoScrollView != null) {
            bind.playlistInfoScrollView.setOnScrollChangeListener(
                    (androidx.core.widget.NestedScrollView.OnScrollChangeListener) (v, x, y, oldX, oldY) -> pageTitle.setScrolled(y));
        }

        bind.playlistNameLabel.setText(playlistPageViewModel.getPlaylist().getName());
        bind.playlistSongCountLabel.setText(getResources().getQuantityString(R.plurals.playlist_song_count_plural, playlistPageViewModel.getPlaylist().getSongCount(), playlistPageViewModel.getPlaylist().getSongCount()));
        bind.playlistDurationLabel.setText(getString(R.string.playlist_duration, MusicUtil.getReadableDurationString(playlistPageViewModel.getPlaylist().getDuration(), false)));

        bind.animToolbar.setNavigationOnClickListener(v -> {
            hideKeyboard(v);
            activity.navController.navigateUp();
        });

        Objects.requireNonNull(bind.animToolbar.getOverflowIcon()).setTint(requireContext().getResources().getColor(R.color.titleTextColor, null));
    }

    // A playlist the server marks read-only or that belongs to another user has no Edit, Rename, Delete or
    // Remove from playlist anywhere (PlaylistWriteAccess): the note under the title says why.
    private void initReadOnlyNote() {
        bind.playlistReadOnlyLabel.setVisibility(readOnlyNoteVisibility(PlaylistWriteAccess.canChange(playlistPageViewModel.getPlaylist())));
    }

    /** The note is shown for a playlist the user cannot change and gone for one they can. */
    @androidx.annotation.VisibleForTesting
    static int readOnlyNoteVisibility(boolean writable) {
        return writable ? View.GONE : View.VISIBLE;
    }

    /**
     * The index the song menu removes by, or -1 for no Remove from playlist: while a write is out, and for
     * a playlist the user cannot change.
     */
    @androidx.annotation.VisibleForTesting
    static int songMenuIndex(int index, boolean writing, boolean writable) {
        return writing || !writable ? -1 : index;
    }

    private void hideKeyboard(View view) {
        InputMethodManager imm = (InputMethodManager) requireActivity().getSystemService(Context.INPUT_METHOD_SERVICE);
        imm.hideSoftInputFromWindow(view.getWindowToken(), 0);
    }

    private void initMusicButton() {

        playlistPageViewModel.getPlaylistSongLiveList()
                        .observe(getViewLifecycleOwner(), songs -> {
                            if (songs != null) {

                                bind.playlistPagePlayButton.setEnabled(!songs.isEmpty());
                                bind.playlistPageShuffleButton.setEnabled(!songs.isEmpty());

                                bind.playlistPagePlayButton.setOnClickListener(v -> {
                                    MediaManager.startQueue(mediaBrowserListenableFuture, songs, 0);
                                    activity.setBottomSheetInPeek(true);
                                });
                                bind.playlistPageShuffleButton.setOnClickListener(v -> {
                                    // The minimum star rating applies to a shuffle (Play does not). If every
                                    // song is filtered out nothing starts and the queue is left alone.
                                    List<Child> shuffled = MusicUtil.ratingFiltered(songs);
                                    if (shuffled.isEmpty()) return;
                                    Collections.shuffle(shuffled);
                                    MediaManager.startQueue(mediaBrowserListenableFuture, shuffled, 0);
                                    activity.setBottomSheetInPeek(true);
                                });
                            }
                        });
    }

    private void initBackCover() {
        // Observe with the view lifecycle, not the activity. The view model is
        // activity-scoped, so observing its shared LiveData with requireActivity()
        // left one observer per opened playlist registered for the whole session,
        // each retaining this fragment's view tree (the cover ImageViews) — the
        // heap climbed with every playlist opened until OOM. getViewLifecycleOwner()
        // removes the observer at onDestroyView so the view tree can be collected.
        // See issue #696.
        Playlist playlist = playlistPageViewModel.getPlaylist();

        if (playlist == null || bind == null) return;

        String playlistCoverId = playlist.getCoverArtId();

        if (playlistCoverId != null && !playlistCoverId.trim().isEmpty()) {
            bind.playlistCoverImageViewSingle.setVisibility(View.VISIBLE);

            CustomGlideRequest.Builder
                    .fromPage(requireContext(), playlistCoverId, CustomGlideRequest.ResourceType.Playlist)
                    .build()
                    .into(bind.playlistCoverImageViewSingle);

        } else {
            playlistPageViewModel.getPlaylistSongLiveList().observe(getViewLifecycleOwner(), songs -> {
                if (bind != null && songs != null && !songs.isEmpty()) {

                    List<Child> randomSongs = new ArrayList<>(songs);
                    Collections.shuffle(randomSongs);

                    // Load Top-Left image (round top-left corner only)
                    CustomGlideRequest.Builder
                            .from(requireContext(), !randomSongs.isEmpty() ? randomSongs.get(0).getCoverArtId() : null, CustomGlideRequest.ResourceType.Song)
                            .build()
                            .transform(new GranularRoundedCorners(CustomGlideRequest.cornerRadius(), 0, 0, 0))
                            .into(bind.playlistCoverImageViewTopLeft);

                    // Load Top-Right image (round top-right corner only)
                    CustomGlideRequest.Builder
                            .from(requireContext(), randomSongs.size() > 1 ? randomSongs.get(1).getCoverArtId() : null, CustomGlideRequest.ResourceType.Song)
                            .build()
                            .transform(new GranularRoundedCorners(0, CustomGlideRequest.cornerRadius(), 0, 0))
                            .into(bind.playlistCoverImageViewTopRight);

                    // Load Bottom-Left image (round bottom-left corner only)
                    CustomGlideRequest.Builder
                            .from(requireContext(), randomSongs.size() > 2 ? randomSongs.get(2).getCoverArtId() : null, CustomGlideRequest.ResourceType.Song)
                            .build()
                            .transform(new GranularRoundedCorners(0, 0, 0, CustomGlideRequest.cornerRadius()))
                            .into(bind.playlistCoverImageViewBottomLeft);

                    // Load Bottom-Right image (round bottom-right corner only)
                    CustomGlideRequest.Builder
                            .from(requireContext(), randomSongs.size() > 3 ? randomSongs.get(3).getCoverArtId() : null, CustomGlideRequest.ResourceType.Song)
                            .build()
                            .transform(new GranularRoundedCorners(0, 0, CustomGlideRequest.cornerRadius(), 0))
                            .into(bind.playlistCoverImageViewBottomRight);
                }
            });
        }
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

        // Synchronize scrolling between the list and the header in landscape mode
        androidx.core.widget.NestedScrollView playlistInfoScrollView = bind.playlistInfoScrollView;
        if (playlistInfoScrollView != null) {
            bind.songRecyclerView.addOnScrollListener(new androidx.recyclerview.widget.RecyclerView.OnScrollListener() {
                @Override
                public void onScrolled(@NonNull androidx.recyclerview.widget.RecyclerView recyclerView, int dx, int dy) {
                    super.onScrolled(recyclerView, dx, dy);
                    playlistInfoScrollView.scrollBy(0, dy);
                }
            });
        }

        songHorizontalAdapter = new SongHorizontalAdapter(getViewLifecycleOwner(), this, true, false, null);
        bind.songRecyclerView.setAdapter(songHorizontalAdapter);
        setMediaBrowserListenableFuture();
        reapplyPlayback();

        playlistPageViewModel.getPlaylistSongLiveList().observe(getViewLifecycleOwner(), songs -> {
            songHorizontalAdapter.setItems(songs);
            if (songs != null) {
                // After a pull the view model holds the server's name; the count and the
                // duration below come from the songs themselves.
                Playlist held = playlistPageViewModel.getPlaylist();
                if (held != null && held.getName() != null) {
                    pageTitle.setName(held.getName());
                    bind.playlistNameLabel.setText(held.getName());
                }
                bind.playlistSongCountLabel.setText(getResources().getQuantityString(R.plurals.playlist_song_count_plural, songs.size(), songs.size()));
                long totalDuration = songs.stream().mapToLong(s -> s.getDuration() != null ? s.getDuration() : 0).sum();
                bind.playlistDurationLabel.setText(getString(R.string.playlist_duration, MusicUtil.getReadableDurationString(totalDuration, false)));
                if (playlistPageViewModel.isShowingSavedCopy()) {
                    savedWaitingForSync = songs;
                } else {
                    savedWaitingForSync = null;
                    if (keptSynced) syncIfChanged(songs);
                }
            }
            reapplyPlayback();
        });

        initSongsState();
    }

    /**
     * The song list by the shared screen rule, under the header: the songs, a notice line over
     * them ("Couldn't update"), or one line instead of them ("You're offline, and nothing is saved on your device yet", "Couldn't
     * update", "No songs in this playlist"). While the first load runs the list is empty and the
     * spinner is on, and only then, so it can never stay on. A load that fails reloads by itself
     * when the app is back online.
     */
    private void initSongsState() {
        // A load that ended with no answer leaves the saved songs as the list: a kept playlist
        // works from them as it always did (the list observer waits while the server may still answer).
        playlistPageViewModel.getSongsLoadFailed().observe(getViewLifecycleOwner(), failed -> {
            if (failed == null || savedWaitingForSync == null) return;

            List<Child> waiting = savedWaitingForSync;
            savedWaitingForSync = null;
            if (keptSynced && playlistPageViewModel.songs().getValue() == waiting) syncIfChanged(waiting);
        });

        com.gesaracino.cithara.library.server.ActiveServer.serverIdLiveData().observe(getViewLifecycleOwner(), server ->
                playlistPageViewModel.onServerChanges(com.gesaracino.cithara.library.LibraryGraph.getServerChangeCounter().getCounts().getValue()));
        com.gesaracino.cithara.library.LibraryGraph.getServerChangeCounter().countsLiveData().observe(getViewLifecycleOwner(), playlistPageViewModel::onServerChanges);
        NetworkGraph.getOfflineMode().reconnectsLiveData().observe(getViewLifecycleOwner(), playlistPageViewModel::onReconnects);
    }

    /**
     * Pull to refresh. The layout is around the whole content under the toolbar, so the gesture
     * starts only when the app bar is expanded and the songs (and, in landscape, the info pane) are
     * at their top. The pull is the view model's, which outlives this fragment.
     */
    private void initSwipeRefresh() {
        // playlistInfoScrollView exists in landscape only.
        bind.playlistPageSwipeRefresh.setScrollTargets(bind.appBarLayout, bind.songRecyclerView, bind.playlistInfoScrollView);
        PullController pull = playlistPageViewModel.getPull();
        ListRetry.onTap(bind.playlistTracksRetry, R.string.search_title_playlist, pull::pullByTap);
        playlistPageViewModel.getSongsSectionState().observe(getViewLifecycleOwner(), state -> showSongsState());
        pull.getState().observe(getViewLifecycleOwner(), state -> showSongsState());
        PullBinding.bind(this, bind.playlistPageSwipeRefresh, pull, false, pageSpeaks);
    }

    private void showSongsState() {
        SectionState state = playlistPageViewModel.getSongsSectionState().getValue();
        PullState pull = playlistPageViewModel.getPull().getState().getValue();
        if (bind == null || state == null || pull == null) return;

        ScreenViews.apply(state, bind.songRecyclerView, bind.playlistTracksEmptyLayout,
                bind.playlistTracksMessageTextView, bind.playlistTracksNoticeTextView, R.string.playlist_page_empty,
                true); // the page has its own placeholder while loading
        // A pull's sign is its spinner.
        bind.songRecyclerViewPlaceholder.setVisibility(state == SectionState.LOADING && !pull.getRunning() ? View.VISIBLE : View.GONE);
        pageSpeaks.setValue(PullPage.apply(state, pull, bind.playlistTracksEmptyLayout, bind.playlistTracksMessageTextView,
                bind.playlistTracksRetry, R.string.playlist_page_empty, true));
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
        // The search filter narrows the adapter, so its position is not the index the server
        // removes by. The pressed row's own object is looked for first, because a playlist can
        // hold a song twice and Child compares by value. No index while a remove or an undo is
        // out, which hides the option in the sheet.
        List<Child> songs = playlistPageViewModel.getPlaylistSongLiveList().getValue();
        Child track = bundle.getParcelable(Constants.TRACK_OBJECT);
        if (songs != null) {
            int index = -1;
            for (int i = 0; i < songs.size(); i++) {
                if (songs.get(i) == track) {
                    index = i;
                    break;
                }
            }
            if (index == -1) index = songs.indexOf(track);
            // No index also when the playlist cannot be changed: the sheet then has no Remove from playlist.
            boolean writable = PlaylistWriteAccess.canChange(playlistPageViewModel.getPlaylist());
            bundle.putInt(Constants.ITEM_POSITION, songMenuIndex(index, playlistPageViewModel.isWriting(), writable));
        } else {
            bundle.putInt(Constants.ITEM_POSITION, -1);
        }
        bundle.putString(Constants.PLAYLIST_ID, playlistPageViewModel.getPlaylist().getId());
        bundle.putString(Constants.PLAYLIST_NAME, playlistPageViewModel.getPlaylist().getName());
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
}
