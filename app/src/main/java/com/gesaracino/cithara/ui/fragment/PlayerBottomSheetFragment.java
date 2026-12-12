package com.gesaracino.cithara.ui.fragment;

import android.content.ComponentName;
import android.os.Bundle;
import android.text.TextUtils;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.OptIn;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.fragment.app.Fragment;
import androidx.lifecycle.ViewModelProvider;
import androidx.media3.common.MediaItem;
import androidx.media3.common.MediaMetadata;
import androidx.media3.common.Player;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.session.MediaBrowser;
import androidx.media3.session.MediaController;
import androidx.media3.session.SessionToken;

import com.gesaracino.cithara.R;
import com.gesaracino.cithara.databinding.FragmentPlayerBottomSheetBinding;
import com.gesaracino.cithara.glide.CustomGlideRequest;
import com.gesaracino.cithara.service.MediaManager;
import com.gesaracino.cithara.service.MediaService;
import com.gesaracino.cithara.ui.activity.MainActivity;
import com.gesaracino.cithara.ui.components.SavedQueueOffer;
import com.gesaracino.cithara.ui.playback.LoadingDescription;
import com.gesaracino.cithara.ui.playback.PlayPauseRule;
import com.gesaracino.cithara.ui.playback.PlaybackRing;
import com.gesaracino.cithara.ui.playback.PlaybackStatus;
import com.gesaracino.cithara.ui.playback.PlaybackStatusTracker;
import com.gesaracino.cithara.ui.queue.PlayerQueueBridge;
import com.gesaracino.cithara.viewmodel.PlaybackViewModel;
import com.bumptech.glide.Glide;
import com.gesaracino.cithara.util.Constants;
import com.gesaracino.cithara.util.MappingUtil;
import com.gesaracino.cithara.util.MusicUtil;
import com.gesaracino.cithara.util.RadioCoverArtDownloader;
import com.gesaracino.cithara.util.Preferences;
import com.gesaracino.cithara.util.RepeatingTick;
import com.gesaracino.cithara.viewmodel.PlayerBottomSheetViewModel;
import com.google.common.util.concurrent.ListenableFuture;
import com.google.common.util.concurrent.MoreExecutors;

import java.util.Objects;

@OptIn(markerClass = UnstableApi.class)
public class PlayerBottomSheetFragment extends Fragment {
    private boolean remoteVisible = false;
    private final android.content.SharedPreferences.OnSharedPreferenceChangeListener lanSwitchListener = (prefs, key) -> {
        if (Preferences.LAN_REMOTE_ENABLED.equals(key)) renderRemote(com.gesaracino.cithara.lan.LanRemoteSession.current());
    };
    private String remoteCover = null;
    private String remoteMediaSignature = null;
    // The song the last song, album and artist loads were for, and when: a track change reports its
    // metadata twice and every browser attach reports it again, so the same song is not asked for
    // again within five minutes unless something forces it.
    private String mediaSignature = null;
    private final com.gesaracino.cithara.util.Cooldown mediaLoadCooldown = new com.gesaracino.cithara.util.Cooldown(5 * 60 * 1000L);
    private FragmentPlayerBottomSheetBinding bind;

    private PlayerBottomSheetViewModel playerBottomSheetViewModel;
    private PlaybackViewModel playbackViewModel;
    private PlayerQueueBridge playerQueueBridge;
    private ListenableFuture<MediaBrowser> mediaBrowserListenableFuture;

    // The 1 s update of the header seek bar: one loop per view, running only while the fragment is
    // started and the song plays. It reads the browser through the field, so it never holds a released one.
    private RepeatingTick progressTick;
    private MediaBrowser progressBrowser;
    private boolean started = false;
    private boolean localPlaying = false;

    // The loading ring around the header's play button, and the error line that replaces the artist.
    private PlaybackStatusTracker playbackStatusTracker;
    private LoadingDescription headerLoadingDescription;
    private android.content.res.ColorStateList headerArtistColors;
    private boolean headerFailed;
    private SavedQueueOffer savedQueueOffer;
    private com.gesaracino.cithara.ui.queue.QueueConflictPrompt queueConflictPrompt;
    private boolean conflictOnlyPlayerEntry;
    private boolean conflictOnlyHeader;

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container, @Nullable Bundle savedInstanceState) {
        bind = FragmentPlayerBottomSheetBinding.inflate(inflater, container, false);
        View view = bind.getRoot();

        playerBottomSheetViewModel = new ViewModelProvider(requireActivity()).get(PlayerBottomSheetViewModel.class);
        playbackViewModel = new ViewModelProvider(requireActivity()).get(PlaybackViewModel.class);

        customizeBottomSheetAction();
        initPlaybackStatus();
        progressTick = new RepeatingTick(1000, () -> setProgress(progressBrowser));
        initPlayerController();
        queueConflictPrompt = new com.gesaracino.cithara.ui.queue.QueueConflictPrompt(this);
        queueConflictPrompt.start();
        initQueueBridge(playbackViewModel);
        setHeaderBookmarksButton();
        queueConflictPrompt.getConflict().observe(getViewLifecycleOwner(), conflict -> renderQueueConflictEntry());
        playbackViewModel.getCurrentSongId().observe(getViewLifecycleOwner(), song -> renderQueueConflictEntry());
        com.gesaracino.cithara.lan.LanRemoteSession.state().observe(getViewLifecycleOwner(), this::renderRemote);
        // Settings is a fragment in this activity, so a flipped switch is heard here rather than on resume.
        com.gesaracino.cithara.App.getInstance().getPreferences().registerOnSharedPreferenceChangeListener(lanSwitchListener);

        if (getActivity() instanceof MainActivity) {
            MainActivity activity = (MainActivity) getActivity();
            if (activity.isBottomSheetExpanded()) {
                bind.playerHeaderLayout.getRoot().setAlpha(0f);
                bind.playerHeaderLayout.getRoot().setVisibility(View.GONE);
            }
        }

        return view;
    }

    @Override
    public void onStart() {
        super.onStart();

        started = true;
        initializeMediaBrowser();
        bindMediaController();
    }

    @Override
    public void onStop() {
        started = false;
        // Nothing to update while the app is hidden: the loop goes with the browser.
        if (progressTick != null) progressTick.stop();
        releaseMediaBrowser();
        super.onStop();
    }

    @Override
    public void onDestroyView() {
        super.onDestroyView();
        // Neither the observer nor the pending hide may outlive the view.
        if (queueConflictPrompt != null) queueConflictPrompt.cancel();
        queueConflictPrompt = null;
        conflictOnlyPlayerEntry = false;
        conflictOnlyHeader = false;
        if (savedQueueOffer != null) savedQueueOffer.cancel();
        savedQueueOffer = null;
        if (playerQueueBridge != null && playerQueueBridge.isQueueOpen()) {
            playerQueueBridge.closeQueue();
        }
        playerQueueBridge = null;
        // #777: cancel the self-reposting progress updater. Otherwise its pending
        // Handler message keeps this destroyed fragment alive — and, via the
        // MediaBrowser the runnable captures, the whole MainActivity and its
        // cover-art bitmaps — leaking ~3MB per Activity recreation until OOM.
        if (progressTick != null) progressTick.stop();
        progressTick = null;
        progressBrowser = null;
        com.gesaracino.cithara.App.getInstance().getPreferences().unregisterOnSharedPreferenceChangeListener(lanSwitchListener);
        if (playbackStatusTracker != null) playbackStatusTracker.detach();
        playbackStatusTracker = null;
        remoteVisible = false;
        remoteCover = null;
        remoteMediaSignature = null;
        mediaSignature = null;
        mediaLoadCooldown.reset();
        bind = null;
    }

    private void initPlaybackStatus() {
        headerLoadingDescription = new LoadingDescription(bind.playerHeaderLayout.playerHeaderButton);
        headerArtistColors = bind.playerHeaderLayout.playerHeaderMediaArtistLabel.getTextColors();
        headerFailed = false;
        playbackStatusTracker = new PlaybackStatusTracker(PlaybackStatusTracker::isDeviceOnline, this::renderPlaybackStatus);
    }

    /** The ring around the play button while the song loads; the error line when it failed. */
    private void renderPlaybackStatus(PlaybackStatus status) {
        if (bind == null) return;
        PlaybackRing.show(bind.playerHeaderLayout.playerHeaderBufferingRing, status.getBuffering());
        headerLoadingDescription.set(status.getBuffering() ? getString(R.string.player_buffering_description) : null);

        boolean wasFailed = headerFailed;
        headerFailed = status.getFailure() != null;
        applyHeaderFailure();
        if (wasFailed && !headerFailed && mediaBrowserListenableFuture != null && mediaBrowserListenableFuture.isDone()) {
            // Back to the artist line.
            try {
                setMetadata(mediaBrowserListenableFuture.get().getMediaMetadata(), true);
            } catch (Exception ignored) {
            }
        }
    }

    // While the song failed, the artist line says so in the error colour, and a tap opens the full player.
    private void applyHeaderFailure() {
        android.widget.TextView artist = bind.playerHeaderLayout.playerHeaderMediaArtistLabel;
        if (headerFailed) {
            artist.setText(R.string.player_error_mini);
            artist.setVisibility(View.VISIBLE);
            artist.setTextColor(com.google.android.material.color.MaterialColors.getColor(artist, com.google.android.material.R.attr.colorError));
        } else {
            artist.setTextColor(headerArtistColors);
        }
    }

    private void customizeBottomSheetAction() {
        bind.playerHeaderLayout.playerHeaderRemoteButton.setOnClickListener(v -> com.gesaracino.cithara.lan.LanDevicePicker.toggle(requireActivity()));
        bind.playerHeaderLayout.getRoot().setOnClickListener(view -> {
            ((MainActivity) requireActivity()).expandBottomSheet();
            if (conflictOnlyHeader) goToQueuePage();
        });
    }

    public boolean hasConflictOnlyHeader() {
        return conflictOnlyHeader;
    }

    private void renderQueueConflictEntry() {
        if (bind == null || queueConflictPrompt == null || !(getActivity() instanceof MainActivity)) return;
        boolean hasConflict = queueConflictPrompt.getConflict().getValue() != null;
        boolean empty = playbackViewModel.getCurrentSongId().getValue() == null
                && !com.gesaracino.cithara.lan.LanRemoteSession.isActive();
        if (mediaBrowserListenableFuture == null || !mediaBrowserListenableFuture.isDone()) return;
        try {
            MediaBrowser browser = mediaBrowserListenableFuture.get();
            empty = empty && browser.getCurrentMediaItem() == null && browser.getMediaItemCount() == 0;
        } catch (Exception ignored) {
            return;
        }
        MainActivity activity = (MainActivity) getActivity();
        if (hasConflict && empty) {
            conflictOnlyHeader = true;
            bind.playerHeaderLayout.playerHeaderMediaTitleLabel.setText(R.string.queue_conflict_title);
            bind.playerHeaderLayout.playerHeaderMediaTitleLabel.setVisibility(View.VISIBLE);
            bind.playerHeaderLayout.playerHeaderMediaArtistLabel.setVisibility(View.GONE);
            bind.playerHeaderLayout.playerHeaderButton.setEnabled(false);
            bind.playerHeaderLayout.playerHeaderNextMediaButton.setEnabled(false);
            if (activity.showPlayerEntryForQueueConflict()) conflictOnlyPlayerEntry = true;
        } else {
            if (conflictOnlyHeader) {
                conflictOnlyHeader = false;
                bind.playerHeaderLayout.playerHeaderButton.setEnabled(true);
                if (empty) bind.playerHeaderLayout.playerHeaderMediaTitleLabel.setVisibility(View.GONE);
            }
            if (conflictOnlyPlayerEntry) {
                conflictOnlyPlayerEntry = false;
                if (empty) activity.setBottomSheetInPeek(false);
            }
        }
    }

    private void initPlayerController() {
        if (getChildFragmentManager().findFragmentById(R.id.player_controller_container) == null) {
            getChildFragmentManager().beginTransaction()
                    .replace(R.id.player_controller_container, new PlayerControllerFragment(), "PlayerControllerFragment")
                    .commit();
        }
    }

    private void initQueueBridge(PlaybackViewModel playbackViewModel) {
        playerQueueBridge = new PlayerQueueBridge(
                bind.playerBodyLayout.playerQueueComposeView,
                this,
                playerBottomSheetViewModel,
                playbackViewModel
        );
        playerQueueBridge.init();
    }

    private void initializeMediaBrowser() {
        mediaBrowserListenableFuture = new MediaBrowser.Builder(requireContext(), new SessionToken(requireContext(), new ComponentName(requireContext(), MediaService.class))).buildAsync();
    }

    private void releaseMediaBrowser() {
        progressBrowser = null;
        if (playbackStatusTracker != null) playbackStatusTracker.detach();
        if (mediaBrowserListenableFuture != null && mediaBrowserListenableFuture.isDone()) {
            try {
                MediaManager.onBrowserReleased(mediaBrowserListenableFuture.get());
            } catch (Exception ignored) {
            }
        }
        MediaController.releaseFuture(mediaBrowserListenableFuture);
    }

    private void bindMediaController() {
        mediaBrowserListenableFuture.addListener(() -> {
            try {
                MediaBrowser mediaBrowser = mediaBrowserListenableFuture.get();
                renderQueueConflictEntry();

                mediaBrowser.setShuffleModeEnabled(Preferences.isShuffleModeEnabled());
                mediaBrowser.setRepeatMode(Preferences.getRepeatMode());

                setMediaControllerListener(mediaBrowser);
                if (playbackViewModel != null) {
                    MediaManager.registerPlaybackObserver(mediaBrowserListenableFuture, playbackViewModel);
                }
            } catch (Exception e) {
                e.printStackTrace();
            }
        }, MoreExecutors.directExecutor());
    }

    private void setMediaControllerListener(MediaBrowser mediaBrowser) {
        progressBrowser = mediaBrowser;
        setMediaControllerUI(mediaBrowser);
        setMetadata(mediaBrowser.getMediaMetadata());
        setContentDuration(mediaBrowser.getContentDuration());
        setPlayingState(mediaBrowser.isPlaying());
        updateHeaderPlayPause(mediaBrowser);
        setHeaderMediaController();
        setHeaderNextButtonState(mediaBrowser.hasNextMediaItem());
        playbackStatusTracker.attach(mediaBrowser);

        mediaBrowser.addListener(new Player.Listener() {
            @Override
            public void onMediaItemTransition(@Nullable MediaItem mediaItem, int reason) {
                setMediaControllerUI(mediaBrowser);
                setMetadata(mediaBrowser.getMediaMetadata());
                setContentDuration(mediaBrowser.getContentDuration());
            }

            @Override
            public void onPositionDiscontinuity(@NonNull Player.PositionInfo oldPosition, @NonNull Player.PositionInfo newPosition, int reason) {
                setMediaControllerUI(mediaBrowser);
                setContentDuration(mediaBrowser.getContentDuration());
            }

            @Override
            public void onMediaMetadataChanged(@NonNull MediaMetadata mediaMetadata) {
                setMediaControllerUI(mediaBrowser);
                setMetadata(mediaMetadata);
                setContentDuration(mediaBrowser.getContentDuration());
            }

            @Override
            public void onIsPlayingChanged(boolean isPlaying) {
                setPlayingState(isPlaying);
            }

            @Override
            public void onSkipSilenceEnabledChanged(boolean skipSilenceEnabled) {
                Player.Listener.super.onSkipSilenceEnabledChanged(skipSilenceEnabled);
            }

            @Override
            public void onEvents(Player player, Player.Events events) {
                setHeaderNextButtonState(mediaBrowser.hasNextMediaItem());
                if (PlayPauseRule.changedBy(events)) updateHeaderPlayPause(mediaBrowser);
            }

            @Override
            public void onShuffleModeEnabledChanged(boolean shuffleModeEnabled) {
                Preferences.setShuffleModeEnabled(shuffleModeEnabled);
            }

            @Override
            public void onRepeatModeChanged(int repeatMode) {
                Preferences.setRepeatMode(repeatMode);
            }
        });
    }

    private void setMetadata(MediaMetadata mediaMetadata) {
        setMetadata(mediaMetadata, false);
    }

    /** With {@code reload} the song, album and artist are loaded even when they were just loaded. */
    private void setMetadata(MediaMetadata mediaMetadata, boolean reload) {
        if (com.gesaracino.cithara.lan.LanRemoteSession.isActive() || bind == null) return;
        if (mediaMetadata.extras != null) {
            String signature = com.gesaracino.cithara.ui.playback.MetadataReload.signature(
                    mediaMetadata.extras.getString("type"), mediaMetadata.extras.getString("id"),
                    mediaMetadata.extras.getString("albumId"), mediaMetadata.extras.getString("artistId"),
                    mediaMetadata.extras.getLong("starred", 0), mediaMetadata.extras.getInt("userRating", 0));
            if (com.gesaracino.cithara.ui.playback.MetadataReload.shouldLoad(reload, mediaSignature, signature, mediaLoadCooldown.isDue())) {
                mediaSignature = signature;
                mediaLoadCooldown.mark();
                playerBottomSheetViewModel.setLiveMedia(getViewLifecycleOwner(), mediaMetadata.extras.getString("type"), mediaMetadata.extras.getString("id"),
                        MappingUtil.mapToChild(new MediaItem.Builder().setMediaMetadata(mediaMetadata).build()));
            }
            playerBottomSheetViewModel.setLiveDescription(mediaMetadata.extras.getString("description", null));

            String type = mediaMetadata.extras.getString("type");

            if (Objects.equals(type, Constants.MEDIA_TYPE_RADIO)) {
                // For radio: keep header consistent with full player
                String stationName = mediaMetadata.extras.getString(
                        "stationName",
                        mediaMetadata.artist != null ? String.valueOf(mediaMetadata.artist) : ""
                );

                String artist = mediaMetadata.extras.getString("radioArtist", "");
                String title = mediaMetadata.extras.getString("radioTitle", "");

                String mainTitle;
                if (!TextUtils.isEmpty(artist) && !TextUtils.isEmpty(title)) {
                    mainTitle = artist + " - " + title;
                } else if (!TextUtils.isEmpty(title)) {
                    mainTitle = title;
                } else if (!TextUtils.isEmpty(artist)) {
                    mainTitle = artist;
                } else {
                    mainTitle = stationName;
                }

                bind.playerHeaderLayout.playerHeaderMediaTitleLabel.setText(mainTitle);
                bind.playerHeaderLayout.playerHeaderMediaArtistLabel.setText(stationName);

                bind.playerHeaderLayout.playerHeaderMediaTitleLabel.setVisibility(!TextUtils.isEmpty(mainTitle) ? View.VISIBLE : View.GONE);
                bind.playerHeaderLayout.playerHeaderMediaArtistLabel.setVisibility(!TextUtils.isEmpty(stationName) ? View.VISIBLE : View.GONE);
            } else {
                // Default (music, podcast, etc.)
                bind.playerHeaderLayout.playerHeaderMediaTitleLabel.setText(mediaMetadata.extras.getString("title"));
                bind.playerHeaderLayout.playerHeaderMediaArtistLabel.setText(
                        mediaMetadata.artist != null
                                ? mediaMetadata.artist
                                : ""
                );

                bind.playerHeaderLayout.playerHeaderMediaTitleLabel.setVisibility(mediaMetadata.extras.getString("title") != null && !Objects.equals(mediaMetadata.extras.getString("title"), "") ? View.VISIBLE : View.GONE);
                bind.playerHeaderLayout.playerHeaderMediaArtistLabel.setVisibility(
                        mediaMetadata.extras.getString("artist") != null && !Objects.equals(mediaMetadata.extras.getString("artist"), "")
                                ? View.VISIBLE
                                : View.GONE);
            }

            if (Constants.MEDIA_TYPE_RADIO.equals(mediaMetadata.extras.getString("type"))) {
                com.bumptech.glide.RequestBuilder<android.graphics.drawable.Drawable> request = Glide.with(requireContext())
                        .load(mediaMetadata.artworkUri)
                        .apply(CustomGlideRequest.createRequestOptions(requireContext(),
                                mediaMetadata.extras.getString("coverArtId"), CustomGlideRequest.ResourceType.Radio));
                request = RadioCoverArtDownloader.applyLocalFileSignature(request, mediaMetadata.artworkUri);
                request.into(bind.playerHeaderLayout.playerHeaderMediaCoverImage);
            } else {
                CustomGlideRequest.Builder
                        .fromPlayer(requireContext(), mediaMetadata.extras.getString("coverArtId"), CustomGlideRequest.ResourceType.Song)
                        .build()
                        .into(bind.playerHeaderLayout.playerHeaderMediaCoverImage);
            }
        }
        // A new line of metadata must not wipe the error line.
        if (headerFailed) applyHeaderFailure();
    }


    private void setMediaControllerUI(MediaBrowser mediaBrowser) {
        if (com.gesaracino.cithara.lan.LanRemoteSession.isActive() || bind == null) return;
        if (mediaBrowser.getMediaMetadata().extras != null) {
            switch (mediaBrowser.getMediaMetadata().extras.getString("type", Constants.MEDIA_TYPE_MUSIC)) {
                case Constants.MEDIA_TYPE_PODCAST:
                    bind.playerHeaderLayout.playerHeaderFastForwardMediaButton.setVisibility(View.VISIBLE);
                    bind.playerHeaderLayout.playerHeaderRewindMediaButton.setVisibility(View.VISIBLE);
                    bind.playerHeaderLayout.playerHeaderNextMediaButton.setVisibility(View.GONE);
                    break;
                case Constants.MEDIA_TYPE_MUSIC:
                default:
                    bind.playerHeaderLayout.playerHeaderFastForwardMediaButton.setVisibility(View.GONE);
                    bind.playerHeaderLayout.playerHeaderRewindMediaButton.setVisibility(View.GONE);
                    bind.playerHeaderLayout.playerHeaderNextMediaButton.setVisibility(View.VISIBLE);
                    break;
            }
        }
    }

    private void setContentDuration(long duration) {
        if (com.gesaracino.cithara.lan.LanRemoteSession.isActive() || bind == null) return;
        bind.playerHeaderLayout.playerHeaderSeekBar.setMax((int) (duration / 1000));
    }

    private void setProgress(MediaBrowser mediaBrowser) {
        if (com.gesaracino.cithara.lan.LanRemoteSession.isActive()) {
            if (bind != null) bind.playerHeaderLayout.playerHeaderSeekBar.setProgress((int)
                    (com.gesaracino.cithara.lan.LanRemoteSession.current().positionAt(android.os.SystemClock.elapsedRealtime()) / 1000), true);
            return;
        }
        if (bind != null && mediaBrowser != null)
            bind.playerHeaderLayout.playerHeaderSeekBar.setProgress((int) (mediaBrowser.getCurrentPosition() / 1000), true);
    }

    private void setPlayingState(boolean isPlaying) {
        if (com.gesaracino.cithara.lan.LanRemoteSession.isActive() || bind == null) return;
        localPlaying = isPlaying;
        updateProgressTick();
    }

    /** The loop runs while the fragment is started and the song plays; start() and stop() are safe to repeat. */
    private void updateProgressTick() {
        if (progressTick == null) return;
        if (started && localPlaying) progressTick.start();
        else progressTick.stop();
    }

    /**
     * The header button's icon, from the rule the full player's button uses too: Pause while the song
     * plays, loads or waits for the service's next retry, Play otherwise. Not from isPlaying(), which
     * is false while loading and would show Play for a song that is being tried.
     */
    private void updateHeaderPlayPause(Player player) {
        if (com.gesaracino.cithara.lan.LanRemoteSession.isActive() || bind == null) return;
        setHeaderPlayPauseChecked(PlayPauseRule.showsPause(player));
    }

    // The header button shows play or pause, so its spoken name follows the state.
    private void setHeaderPlayPauseChecked(boolean playing) {
        bind.playerHeaderLayout.playerHeaderButton.setChecked(playing);
        bind.playerHeaderLayout.playerHeaderButton.setContentDescription(getString(playing ? R.string.player_control_pause : R.string.player_control_play));
    }

    private void setHeaderMediaController() {
        bind.playerHeaderLayout.playerHeaderButton.setOnClickListener(view -> {
            if (com.gesaracino.cithara.lan.LanRemoteSession.isActive())
                com.gesaracino.cithara.lan.LanRemoteSession.command(com.gesaracino.cithara.lan.LanRemoteSession.current().getPlayWhenReady() ? "pause" : "play");
            else {
                // What the icon shows is what the tap does: Pause pauses, Play plays. The toggle flipped
                // itself before this click, so the icon is set again from the player.
                MediaBrowser browser = progressBrowser;
                PlayPauseRule.onTap(browser);
                if (browser != null) updateHeaderPlayPause(browser);
                else setHeaderPlayPauseChecked(false);
            }
        });
        bind.playerHeaderLayout.playerHeaderNextMediaButton.setOnClickListener(view -> {
            if (com.gesaracino.cithara.lan.LanRemoteSession.isActive()) com.gesaracino.cithara.lan.LanRemoteSession.command("next");
            else bind.getRoot().findViewById(R.id.exo_next).performClick();
        });
        bind.playerHeaderLayout.playerHeaderRewindMediaButton.setOnClickListener(view -> bind.getRoot().findViewById(R.id.exo_rew).performClick());
        bind.playerHeaderLayout.playerHeaderFastForwardMediaButton.setOnClickListener(view -> bind.getRoot().findViewById(R.id.exo_ffwd).performClick());
    }

    private void setHeaderNextButtonState(boolean isEnabled) {
        if (com.gesaracino.cithara.lan.LanRemoteSession.isActive() || bind == null) return;
        bind.playerHeaderLayout.playerHeaderNextMediaButton.setEnabled(isEnabled);
        bind.playerHeaderLayout.playerHeaderNextMediaButton.setAlpha(isEnabled ? (float) 1.0 : (float) 0.3);
    }

    public View getPlayerHeader() {
        return bind != null ? bind.playerHeaderLayout.getRoot() : null;
    }

    private void renderRemote(com.gesaracino.cithara.lan.LanRemoteState state) {
        if (bind == null) return;
        bind.playerHeaderLayout.playerHeaderRemoteButton.setVisibility(
                com.gesaracino.cithara.lan.LanDevicePicker.isOffered() ? View.VISIBLE : View.GONE);
        bind.playerHeaderLayout.playerHeaderRemoteButton.setSelected(state.getActive());
        bind.playerHeaderLayout.playerHeaderRemoteButton.setContentDescription(
                state.getActive() ? getString(R.string.lan_controlling, state.getName()) : getString(R.string.lan_play_on));
        androidx.appcompat.widget.TooltipCompat.setTooltipText(bind.playerHeaderLayout.playerHeaderRemoteButton,
                bind.playerHeaderLayout.playerHeaderRemoteButton.getContentDescription());
        boolean wasRemote = remoteVisible;
        remoteVisible = state.getActive();
        if (remoteVisible) {
            if (!wasRemote) ((MainActivity) requireActivity()).setBottomSheetInPeek(true);
            com.gesaracino.cithara.subsonic.models.Child song = com.gesaracino.cithara.lan.LanRemoteSession.currentSong();
            String signature = song.getId() + ":" + song.getAlbumId() + ":" + song.getArtistId();
            if (!Objects.equals(remoteMediaSignature, signature)) {
                remoteMediaSignature = signature;
                String type = song.getId().isEmpty() ? null : Constants.MEDIA_TYPE_MUSIC;
                playerBottomSheetViewModel.setLiveMedia(getViewLifecycleOwner(), type, song.getId(), song);
                playerBottomSheetViewModel.setLiveDescription(null);
            }
            bind.playerHeaderLayout.playerHeaderMediaTitleLabel.setText(state.getTitle().isEmpty() ? getString(R.string.lan_no_track) : state.getTitle());
            bind.playerHeaderLayout.playerHeaderMediaTitleLabel.setVisibility(View.VISIBLE);
            bind.playerHeaderLayout.playerHeaderMediaArtistLabel.setText(getString(R.string.lan_device_status, state.getName(),
                    getString(state.getError() != 0 ? state.getError() : state.getConnected() ? R.string.lan_remote_active : R.string.lan_connecting)));
            bind.playerHeaderLayout.playerHeaderMediaArtistLabel.setVisibility(View.VISIBLE);
            setHeaderPlayPauseChecked(state.getPlayWhenReady());
            bind.playerHeaderLayout.playerHeaderButton.setEnabled(state.getConnected() && state.getCount() > 0);
            bind.playerHeaderLayout.playerHeaderNextMediaButton.setVisibility(View.VISIBLE);
            bind.playerHeaderLayout.playerHeaderNextMediaButton.setEnabled(state.getConnected() && state.getHasNext());
            bind.playerHeaderLayout.playerHeaderNextMediaButton.setAlpha(state.getConnected() ? 1f : .3f);
            bind.playerHeaderLayout.playerHeaderRewindMediaButton.setVisibility(View.GONE);
            bind.playerHeaderLayout.playerHeaderFastForwardMediaButton.setVisibility(View.GONE);
            bind.playerHeaderLayout.playerHeaderBookmarkMediaButton.setVisibility(View.GONE);
            bind.playerHeaderLayout.playerHeaderSeekBar.setMax((int) (state.getDuration() / 1000));
            bind.playerHeaderLayout.playerHeaderSeekBar.setProgress((int) (state.getPosition() / 1000));
            if (!Objects.equals(remoteCover, state.getCoverId())) {
                remoteCover = state.getCoverId();
                CustomGlideRequest.Builder.fromPlayer(requireContext(), remoteCover.isEmpty() ? null : remoteCover,
                        CustomGlideRequest.ResourceType.Song).build().into(bind.playerHeaderLayout.playerHeaderMediaCoverImage);
            }
        } else if (wasRemote) {
            remoteCover = null;
            remoteMediaSignature = null;
            bind.playerHeaderLayout.playerHeaderButton.setEnabled(true);
            if (mediaBrowserListenableFuture != null && mediaBrowserListenableFuture.isDone()) {
                try {
                    MediaBrowser player = mediaBrowserListenableFuture.get();
                    setMediaControllerUI(player); setMetadata(player.getMediaMetadata(), true);
                    setPlayingState(player.isPlaying()); updateHeaderPlayPause(player); setContentDuration(player.getContentDuration());
                    setHeaderNextButtonState(player.hasNextMediaItem()); setProgress(player);
                    if (player.getMediaItemCount() == 0) ((MainActivity) requireActivity()).setBottomSheetInPeek(false);
                } catch (Exception ignored) { }
            }
        }
        renderQueueConflictEntry();
    }

    /** Called when the player collapses: closes what was opened over it, the queue and the lyrics. */
    public void goBackToFirstPage() {
        if (getContext() == null || !isAdded() || getView() == null) return;
        if (playerQueueBridge != null && playerQueueBridge.isQueueOpen()) {
            playerQueueBridge.closeQueue();
        }
        PlayerLyricsSheetFragment.dismissIfShown(requireActivity().getSupportFragmentManager());
    }

    public void goToQueuePage() {
        if (getContext() == null || !isAdded() || getView() == null) return;
        if (playerQueueBridge != null) {
            playerQueueBridge.openQueue();
        }
    }

    /** The player sheet can be dragged unless the queue sheet is open over it. */
    public void updateBottomSheetDraggableState() {
        boolean isQueueOpen = playerQueueBridge != null && playerQueueBridge.isQueueOpen();
        if (getActivity() instanceof MainActivity) {
            ((MainActivity) getActivity()).setBottomSheetDraggableState(!isQueueOpen);
        }
        PlayerControllerFragment playerControllerFragment = (PlayerControllerFragment) getChildFragmentManager()
                .findFragmentByTag("PlayerControllerFragment");
        if (playerControllerFragment != null) {
            playerControllerFragment.updateQueueButtonTint(isQueueOpen);
        }
    }

    /** Reopen an unresolved server-queue conflict from the existing Load saved queue action. */
    public boolean reviewQueueConflict() {
        return queueConflictPrompt != null && queueConflictPrompt.reopen();
    }

    public com.gesaracino.cithara.ui.queue.QueueConflictPrompt getQueueConflictPrompt() {
        return queueConflictPrompt;
    }

    public ListenableFuture<MediaBrowser> getMediaBrowserListenableFuture() {
        return mediaBrowserListenableFuture;
    }

    private void setHeaderBookmarksButton() {
        if (Preferences.isSyncronizationEnabled()) {
            // One request per setup. The button shows when the answer arrives and goes away
            // Constants.LOAD_BUTTON_VISIBLE_MS after it was shown, however late that is.
            savedQueueOffer = new SavedQueueOffer(
                    bind.playerHeaderLayout.playerHeaderBookmarkMediaButton,
                    getViewLifecycleOwner().getLifecycle(),
                    playerBottomSheetViewModel.getPlayQueue(),
                    com.gesaracino.cithara.lan.LanRemoteSession::isActive,
                    (entries, index, startPositionMs) ->
                            {
                                if (reviewQueueConflict()) {
                                    goToQueuePage();
                                } else {
                                    MediaManager.startQueue(mediaBrowserListenableFuture, entries, index, startPositionMs);
                                }
                            });
            savedQueueOffer.start();
        }
    }
}
