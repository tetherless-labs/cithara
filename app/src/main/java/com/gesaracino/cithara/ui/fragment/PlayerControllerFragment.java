package com.gesaracino.cithara.ui.fragment;

import androidx.media3.ui.DefaultTimeBar;
import android.annotation.SuppressLint;
import android.text.Layout;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.TextPaint;
import android.text.style.ClickableSpan;
import android.view.GestureDetector;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.SoundEffectConstants;
import androidx.annotation.Nullable;
import androidx.core.view.ViewCompat;
import com.google.android.material.color.MaterialColors;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.os.Bundle;
import android.os.IBinder;
import android.text.TextUtils;
import android.util.Log;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.RatingBar;
import android.widget.TextView;
import android.widget.ToggleButton;

import androidx.annotation.NonNull;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.Observer;
import androidx.fragment.app.Fragment;
import androidx.lifecycle.ViewModelProvider;
import androidx.media3.common.Format;
import androidx.media3.common.MediaMetadata;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.PlaybackParameters;
import androidx.media3.common.Player;
import androidx.media3.common.Tracks;
import androidx.media3.common.util.RepeatModeUtil;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.session.MediaBrowser;
import androidx.media3.session.SessionToken;
import androidx.navigation.NavController;
import androidx.navigation.NavOptions;
import androidx.navigation.fragment.NavHostFragment;
import androidx.viewpager2.widget.ViewPager2;

import com.gesaracino.cithara.R;
import com.gesaracino.cithara.databinding.InnerFragmentPlayerControllerBinding;
import com.gesaracino.cithara.service.MediaManager;
import com.gesaracino.cithara.service.MediaService;
import com.gesaracino.cithara.subsonic.models.Child;
import com.gesaracino.cithara.ui.activity.MainActivity;
import com.gesaracino.cithara.ui.feedback.ActionFeedback;
import com.gesaracino.cithara.ui.feedback.OfflineNotice;
import com.gesaracino.cithara.ui.dialog.PlaybackSpeedDialog;
import com.gesaracino.cithara.ui.dialog.PlaylistChooserDialog;
import com.gesaracino.cithara.ui.dialog.SleepTimerDialog;
import com.gesaracino.cithara.util.SleepTimerManager;

import android.content.res.ColorStateList;
import com.gesaracino.cithara.ui.dialog.RatingDialog;
import com.gesaracino.cithara.ui.playback.RateChipState;
import com.gesaracino.cithara.ui.dialog.TrackInfoDialog;
import com.gesaracino.cithara.ui.fragment.pager.PlayerControllerHorizontalPager;
import com.gesaracino.cithara.util.AssetLinkUtil;
import com.gesaracino.cithara.util.Constants;
import com.gesaracino.cithara.util.DownloadUtil;
import com.gesaracino.cithara.util.PlayerFormatLabel;
import com.gesaracino.cithara.upnp.UpnpPlayer;
import com.gesaracino.cithara.util.MusicUtil;
import com.gesaracino.cithara.util.Preferences;
import com.gesaracino.cithara.viewmodel.InstantMixResult;
import com.gesaracino.cithara.viewmodel.PlayerBottomSheetViewModel;
import com.gesaracino.cithara.viewmodel.RatingViewModel;
import com.gesaracino.cithara.library.rating.RatingState;
import com.gesaracino.cithara.library.rating.RatingItemType;
import com.gesaracino.cithara.library.rating.RatingTarget;
import com.gesaracino.cithara.ui.rating.RatingPresentation;
import com.gesaracino.cithara.util.FavoriteRegistry;
import com.google.android.material.bottomsheet.BottomSheetDragHandleView;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.chip.Chip;
import com.google.android.material.progressindicator.CircularProgressIndicator;
import com.gesaracino.cithara.ui.playback.LoadingDescription;
import com.gesaracino.cithara.ui.playback.PlayPauseRule;
import com.gesaracino.cithara.ui.playback.PlaybackRing;
import com.gesaracino.cithara.ui.playback.PlaybackStatus;
import com.gesaracino.cithara.ui.playback.PlaybackStatusTracker;
import com.google.android.material.elevation.SurfaceColors;
import com.google.common.util.concurrent.ListenableFuture;
import com.google.common.util.concurrent.MoreExecutors;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

@UnstableApi
public class PlayerControllerFragment extends Fragment {
    private static final String TAG = "PlayerCoverFragment";

    private InnerFragmentPlayerControllerBinding bind;
    private com.gesaracino.cithara.lan.LanPlayerAdapter remotePlayer;
    private final android.content.SharedPreferences.OnSharedPreferenceChangeListener lanSwitchListener = (prefs, key) -> {
        // The LAN switch and the selected equalizer decide which action chips are offered.
        updateConditionalChips();
    };
    private boolean renderingRemote;
    private ViewPager2 playerMediaCoverViewPager;
    private BottomSheetDragHandleView dragHandle;
    private Chip chipLike;
    private Chip chipRate;
    private Chip chipDownload;
    private Chip chipAddToPlaylist;
    private Chip chipInstantMix;
    private Chip chipLyrics;
    private Chip chipEqualizer;
    private Chip chipLan;
    private RatingViewModel ratingViewModel;
    private RatingBar songRatingBar;
    private TextView ratingPendingText;
    private LiveData<Boolean> playerFavoriteState;
    private Observer<Boolean> playerFavoriteObserver;
    private String playerFavoriteSongId;

    private RatingTarget playerRatingTarget;
    private String playerRatingSongId;
    /** Type of the playing item (null: not known yet; the star bar is hidden and a tap is ignored until setMediaControllerUI sets the type). */
    @Nullable private String playerMediaType;
    private LiveData<RatingState> playerRatingState;
    private Observer<RatingState> playerRatingObserver;
    private TextView playerMediaTitleLabel;
    private TextView playerArtistNameLabel;
    private View.OnTouchListener artistLineTouchListener;
    private int artistLineArtistAction = View.NO_ID;
    private int artistLineAlbumAction = View.NO_ID;
    private Chip playbackSpeedButton;
    private ToggleButton skipSilenceToggleButton;
    private Chip playerMediaExtension;
    // The two parts of the format chip's text, and the metadata its tap opens the track info of.
    private String formatExtension = "";
    private String formatBitrate;
    private MediaMetadata trackInfoMetadata;
    private View playerQuickActionView;
    private MaterialButton playerOpenQueueButton;
    private LinearLayout ratingContainer;
    private MaterialButton sleepTimerButton;
    // The loading ring around the play button and the card for a song that failed to play.
    private CircularProgressIndicator bufferingRing;
    private LoadingDescription playButtonLoadingDescription;
    // The play/pause button. Media3's PlayerControlView would overwrite the icon of a button with its
    // own id at every update (Play after each failed attempt), so this one has an id of its own and
    // the icon comes from PlayPauseRule, like the mini player's. The listener follows the player the
    // controls are on (the phone's, or the LAN receiver's).
    private android.widget.ImageButton playPauseButton;
    private Player playPausePlayer;
    private Boolean playPauseShowsPause;
    private final Player.Listener playPauseListener = new Player.Listener() {
        @Override
        public void onEvents(@NonNull Player player, @NonNull Player.Events events) {
            if (PlayPauseRule.changedBy(events)) renderPlayPause();
        }
    };
    private View playerErrorCard;
    private TextView playerErrorReason;
    private TextView playerStillTrying;
    private MaterialButton playerErrorSkip;
    private PlaybackStatusTracker playbackStatusTracker;

    private MainActivity activity;
    private PlayerBottomSheetViewModel playerBottomSheetViewModel;
    private ListenableFuture<MediaBrowser> mediaBrowserListenableFuture;

    private MediaService.LocalBinder mediaServiceBinder;
    private boolean isServiceBound = false;

    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, ViewGroup container, Bundle savedInstanceState) {
        activity = (MainActivity) getActivity();

        bind = InnerFragmentPlayerControllerBinding.inflate(inflater, container, false);
        View view = bind.getRoot();

        playerBottomSheetViewModel = new ViewModelProvider(requireActivity()).get(PlayerBottomSheetViewModel.class);
        ratingViewModel = new ViewModelProvider(requireActivity()).get(RatingViewModel.class);

        init();
        remotePlayer = new com.gesaracino.cithara.lan.LanPlayerAdapter();
        // Settings is a fragment in this activity, so a flipped switch is heard here rather than on resume.
        com.gesaracino.cithara.App.getInstance().getPreferences().registerOnSharedPreferenceChangeListener(lanSwitchListener);
        com.gesaracino.cithara.lan.LanRemoteSession.state().observe(getViewLifecycleOwner(), state -> refreshPlaybackDestination());
        com.gesaracino.cithara.lan.LanRemoteSession.queueState().observe(getViewLifecycleOwner(), queue -> refreshPlaybackDestination());
        initDragHandle();
        styleTimeBar();
        initActionChips();
        initQuickActionView();
        initCoverView();
        initMediaListenable();
        initArtistAlbumLine();
        // The title is plain text; holding it copies it.
        setupCopyTextOnLongTap(playerMediaTitleLabel);

        // Sync UI immediately in case a timer survived a rotation.
        updateSleepTimerUI();

        return view;
    }

    @Override
    public void onStart() {
        super.onStart();
        initializeBrowser();
        bindMediaController();
    }

    @Override
    public void onStop() {
        releaseBrowser();
        super.onStop();
    }

    @Override
    public void onDestroyView() {
        super.onDestroyView();
        com.gesaracino.cithara.App.getInstance().getPreferences().unregisterOnSharedPreferenceChangeListener(lanSwitchListener);
        setControlsPlayer(null);
        playPauseButton = null;
        if (playbackStatusTracker != null) playbackStatusTracker.detach();
        playbackStatusTracker = null;
        if (playerFavoriteState != null && playerFavoriteObserver != null) playerFavoriteState.removeObserver(playerFavoriteObserver);
        playerFavoriteState = null;
        playerFavoriteObserver = null;
        playerFavoriteSongId = null;
        if (playerRatingState != null && playerRatingObserver != null) playerRatingState.removeObserver(playerRatingObserver);
        playerRatingState = null;
        playerRatingObserver = null;
        playerRatingTarget = null;
        playerRatingSongId = null;
        playerMediaType = null;
        if (remotePlayer != null) remotePlayer.release();
        remotePlayer = null;
        bind = null;
    }

    private void refreshPlaybackDestination() {
        if (bind == null || remotePlayer == null) return;
        updateConditionalChips();
        if (com.gesaracino.cithara.lan.LanRemoteSession.isActive()) {
            remotePlayer.refresh();
            setControlsPlayer(remotePlayer);
            com.gesaracino.cithara.lan.LanRemoteState state = com.gesaracino.cithara.lan.LanRemoteSession.current();
            chipLan.setText(getString(R.string.lan_operating_on, state.getName()));
            chipLan.setContentDescription(getString(R.string.lan_controlling, state.getName()));
            chipLan.setSelected(true);
            bind.nowPlayingMediaControllerView.setShowShuffleButton(true);
            bind.nowPlayingMediaControllerView.setRepeatToggleModes(RepeatModeUtil.REPEAT_TOGGLE_MODE_ALL | RepeatModeUtil.REPEAT_TOGGLE_MODE_ONE);
            bind.nowPlayingMediaControllerView.setShowRewindButton(false);
            bind.nowPlayingMediaControllerView.setShowFastForwardButton(false);
            bind.nowPlayingMediaControllerView.setShowPreviousButton(true);
            bind.nowPlayingMediaControllerView.setShowNextButton(true);
            playbackSpeedButton.setVisibility(View.VISIBLE);
            skipSilenceToggleButton.setVisibility(View.GONE);
            setPlayingMediaType(Constants.MEDIA_TYPE_MUSIC);
            setLikeChipsVisible(true);
            setSongActionChipsVisible(true);
            var displayedSong = playerBottomSheetViewModel.getLiveMedia().getValue();
            setLikeChipsEnabled(displayedSong != null && Objects.equals(displayedSong.getId(), state.getMediaId()));
            renderingRemote = true;
            try {
                MediaMetadata metadata = com.gesaracino.cithara.lan.LanPlayerAdapter.metadata(com.gesaracino.cithara.lan.LanRemoteSession.currentSong());
                setMetadata(metadata);
                setMediaInfo(metadata);
                playbackSpeedButton.setText(getString(R.string.player_playback_speed, state.getSpeed()));
                updateSleepTimerUI();
            } finally { renderingRemote = false; }
        } else {
            chipLan.setText(R.string.lan_play_on);
            chipLan.setContentDescription(getString(R.string.lan_play_on));
            chipLan.setSelected(false);
            setLikeChipsEnabled(true);
            MediaBrowser browser = getBrowser();
            if (browser != null) {
                setControlsPlayer(browser);
                setMediaControllerUI(browser);
                setMetadata(browser.getMediaMetadata());
                setMediaInfo(browser.getMediaMetadata());
            }
        }
    }

    private void init() {
        playerMediaCoverViewPager = bind.getRoot().findViewById(R.id.player_media_cover_view_pager);
        dragHandle = bind.getRoot().findViewById(R.id.player_drag_handle);
        chipLike = bind.getRoot().findViewById(R.id.player_chip_like);
        chipRate = bind.getRoot().findViewById(R.id.player_chip_rate);
        chipDownload = bind.getRoot().findViewById(R.id.player_chip_download);
        chipAddToPlaylist = bind.getRoot().findViewById(R.id.player_chip_add_to_playlist);
        chipInstantMix = bind.getRoot().findViewById(R.id.player_chip_instant_mix);
        chipLyrics = bind.getRoot().findViewById(R.id.player_chip_lyrics);
        chipEqualizer = bind.getRoot().findViewById(R.id.player_chip_equalizer);
        chipLan = bind.getRoot().findViewById(R.id.player_chip_lan);
        playerMediaTitleLabel = bind.getRoot().findViewById(R.id.player_media_title_label);
        playerArtistNameLabel = bind.getRoot().findViewById(R.id.player_artist_name_label);
        playbackSpeedButton = bind.getRoot().findViewById(R.id.player_playback_speed_button);
        skipSilenceToggleButton = bind.getRoot().findViewById(R.id.player_skip_silence_toggle_button);
        playerMediaExtension = bind.getRoot().findViewById(R.id.player_media_extension);
        playerQuickActionView = bind.getRoot().findViewById(R.id.player_quick_action_view);
        playerOpenQueueButton = bind.getRoot().findViewById(R.id.player_open_queue_button);
        songRatingBar = bind.getRoot().findViewById(R.id.song_rating_bar);
        ratingPendingText = bind.getRoot().findViewById(R.id.rating_pending_text);
        ratingContainer = bind.getRoot().findViewById(R.id.rating_container);
        sleepTimerButton = bind.getRoot().findViewById(R.id.player_sleep_timer_button);
        initPlaybackStatusViews();
        checkAndSetRatingContainerVisibility();
    }

    private void initPlaybackStatusViews() {
        bufferingRing = bind.getRoot().findViewById(R.id.player_buffering_ring);
        playPauseButton = bind.getRoot().findViewById(R.id.player_play_pause);
        playPauseButton.setOnClickListener(v -> PlayPauseRule.onTap(playPausePlayer));
        playButtonLoadingDescription = new LoadingDescription(playPauseButton);
        renderPlayPause();
        playerErrorCard = bind.getRoot().findViewById(R.id.player_error_card);
        playerErrorReason = bind.getRoot().findViewById(R.id.player_error_reason);
        playerStillTrying = bind.getRoot().findViewById(R.id.player_still_trying);
        playerErrorSkip = bind.getRoot().findViewById(R.id.player_error_skip);
        // Retry prepares the player again and plays from where it stopped; Skip plays the next song.
        bind.getRoot().findViewById(R.id.player_error_retry).setOnClickListener(v -> {
            MediaBrowser browser = getBrowser();
            if (browser == null) return;
            browser.prepare();
            browser.play();
        });
        playerErrorSkip.setOnClickListener(v -> {
            MediaBrowser browser = getBrowser();
            if (browser == null) return;
            browser.seekToNextMediaItem();
            browser.prepare();
            browser.play();
        });
        playbackStatusTracker = new PlaybackStatusTracker(PlaybackStatusTracker::isDeviceOnline, this::renderPlaybackStatus);
    }

    /** Puts the controls on [player] (null: none) and makes the play/pause button follow it. */
    private void setControlsPlayer(@Nullable Player player) {
        if (bind != null) bind.nowPlayingMediaControllerView.setPlayer(player);
        if (playPausePlayer != player) {
            if (playPausePlayer != null) playPausePlayer.removeListener(playPauseListener);
            playPausePlayer = player;
            if (player != null) player.addListener(playPauseListener);
        }
        renderPlayPause();
    }

    /** The button's icon, spoken name and enabled state, from PlayPauseRule and the player's commands. */
    private void renderPlayPause() {
        if (playPauseButton == null) return;
        Player player = playPausePlayer;
        boolean pause = player != null && PlayPauseRule.showsPause(player);
        if (playPauseShowsPause == null || playPauseShowsPause != pause) {
            playPauseShowsPause = pause;
            playPauseButton.setImageResource(pause ? R.drawable.ic_pause : R.drawable.ic_play);
            playPauseButton.setContentDescription(getString(pause ? R.string.player_control_pause : R.string.player_control_play));
        }
        boolean enabled = player != null && androidx.media3.common.util.Util.shouldEnablePlayPauseButton(player);
        playPauseButton.setEnabled(enabled);
        playPauseButton.setAlpha(enabled ? 1f : 0.3f);
    }

    /** The ring around the play button while the song loads, and the card when it failed. */
    private void renderPlaybackStatus(PlaybackStatus status) {
        if (bind == null) return;
        PlaybackRing.show(bufferingRing, status.getBuffering());
        playButtonLoadingDescription.set(status.getBuffering() ? getString(R.string.player_buffering_description) : null);

        // After about 10 s of loading: "Still trying to reach the server…" (not under the error card).
        playerStillTrying.setVisibility(status.getStillTrying() && status.getFailure() == null ? View.VISIBLE : View.GONE);

        boolean failed = status.getFailure() != null;
        if (failed) {
            playerErrorReason.setText(status.failureText(requireContext()));
            MediaBrowser browser = getBrowser();
            playerErrorSkip.setVisibility(browser != null && browser.hasNextMediaItem() ? View.VISIBLE : View.GONE);
        }
        playerErrorCard.setVisibility(failed ? View.VISIBLE : View.GONE);
        // The cover steps back while the card is up.
        playerMediaCoverViewPager.setAlpha(failed ? 0.55f : 1f);
    }

    /**
     * The drag handle drives the sheet the player lives in: dragging it, or the rest of the sheet, moves
     * the sheet, and a tap or the accessibility click collapses it. It is wired here because the handle
     * is inflated by the controller view, so it cannot count on finding the sheet's behavior by itself.
     */
    /**
     * Media3's time bar reads its colors as plain integers, while a theme color can be a color
     * state list (Material's surface containers, dark theme, dynamic colors on Android 12+): set
     * from the layout, those crash the inflation. Resolved here instead.
     */
    private void styleTimeBar() {
        DefaultTimeBar timeBar = bind.getRoot().findViewById(R.id.exo_progress);
        if (timeBar == null) return;
        int played = MaterialColors.getColor(timeBar, androidx.appcompat.R.attr.colorPrimary);
        timeBar.setPlayedColor(played);
        timeBar.setScrubberColor(played);
        timeBar.setBufferedColor(MaterialColors.getColor(timeBar, com.google.android.material.R.attr.colorSecondaryContainer));
        timeBar.setUnplayedColor(MaterialColors.getColor(timeBar, com.google.android.material.R.attr.colorSurfaceContainerHighest));
    }

    private void initDragHandle() {
        dragHandle.setContentDescription(getString(R.string.player_drag_handle));
        dragHandle.setOnClickListener(v -> {
            if (activity != null) activity.collapseBottomSheetDelayed();
        });
    }

    /** The song's actions, one chip each. The equalizer and the LAN chips come and go: see {@link #updateConditionalChips()}. */
    private void initActionChips() {
        chipLike.setOnCheckedChangeListener((chip, checked) ->
                chipLike.setText(checked ? R.string.player_action_liked : R.string.player_action_like));
        chipRate.setOnClickListener(v -> openRatingDialog());
        chipDownload.setOnClickListener(v -> downloadCurrentSong());
        chipAddToPlaylist.setOnClickListener(v -> openAddToPlaylistDialog());
        chipInstantMix.setOnClickListener(v -> startInstantMix());
        chipLyrics.setOnClickListener(v -> PlayerLyricsSheetFragment.show(requireActivity().getSupportFragmentManager()));
        chipEqualizer.setOnClickListener(v -> navigateToEqualizerFragment());
        chipLan.setOnClickListener(v -> com.gesaracino.cithara.lan.LanDevicePicker.toggle(requireActivity()));
        updateConditionalChips();
    }

    private void initQuickActionView() {
        // Always shown: it holds Up next and the timer. (The quick_action_visible preference that
        // holding the format used to toggle is no longer read.)
        playerQuickActionView.setVisibility(View.VISIBLE);
        updateQueueButtonTint(false);

        playerOpenQueueButton.setOnClickListener(view -> {
            PlayerBottomSheetFragment playerBottomSheetFragment = (PlayerBottomSheetFragment) requireActivity()
                    .getSupportFragmentManager().findFragmentByTag("PlayerBottomSheet");
            if (playerBottomSheetFragment != null) {
                playerBottomSheetFragment.goToQueuePage();
            }
        });
    }

    private void initializeBrowser() {
        mediaBrowserListenableFuture = new MediaBrowser.Builder(requireContext(),
                new SessionToken(requireContext(), new ComponentName(requireContext(), MediaService.class)))
                .buildAsync();
    }

    private void releaseBrowser() {
        SleepTimerManager.getInstance().setTickListener(null);
        if (playbackStatusTracker != null) playbackStatusTracker.detach();
        MediaBrowser.releaseFuture(mediaBrowserListenableFuture);
    }

    private void bindMediaController() {
        mediaBrowserListenableFuture.addListener(() -> {
            try {
                MediaBrowser mediaBrowser = mediaBrowserListenableFuture.get();

                setControlsPlayer(com.gesaracino.cithara.lan.LanRemoteSession.isActive() ? remotePlayer : mediaBrowser);
                mediaBrowser.setShuffleModeEnabled(Preferences.isShuffleModeEnabled());
                mediaBrowser.setRepeatMode(Preferences.getRepeatMode());
                setMediaControllerListener(mediaBrowser);
                initSleepTimerButton(mediaBrowser);
                initPlaybackSpeedButton(mediaBrowser);
                refreshPlaybackDestination();
            } catch (Exception e) {
                e.printStackTrace();
            }
        }, MoreExecutors.directExecutor());
    }

    private void setMediaControllerListener(MediaBrowser mediaBrowser) {
        setMediaControllerUI(mediaBrowser);
        setMetadata(mediaBrowser.getMediaMetadata());
        setMediaInfo(mediaBrowser.getMediaMetadata());
        playbackStatusTracker.attach(mediaBrowser);

        mediaBrowser.addListener(new Player.Listener() {
            @Override
            public void onMediaMetadataChanged(@NonNull MediaMetadata mediaMetadata) {
                setMediaControllerUI(mediaBrowser);
                setMetadata(mediaMetadata);
                setMediaInfo(mediaMetadata);
            }

            @Override
            public void onTracksChanged(@NonNull Tracks tracks) {
                setMediaFormatFromFileReturnedByServer();
            }

            @Override
            public void onPlaybackStateChanged(int playbackState) {
                if (playbackState == Player.STATE_READY) {
                    setMediaFormatFromFileReturnedByServer();
                }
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
        if (bind == null || (com.gesaracino.cithara.lan.LanRemoteSession.isActive() && !renderingRemote)) return;
        String type = mediaMetadata.extras != null ? mediaMetadata.extras.getString("type") : null;

        if (Objects.equals(type, Constants.MEDIA_TYPE_RADIO)) {
            // For radio: always read from extras first (radioArtist, radioTitle,
            // stationName)
            // MediaMetadata.title/artist are formatted for notification
            String stationName = mediaMetadata.extras != null
                    ? mediaMetadata.extras.getString("stationName",
                            mediaMetadata.artist != null ? String.valueOf(mediaMetadata.artist) : "")
                    : mediaMetadata.artist != null ? String.valueOf(mediaMetadata.artist) : "";

            String artist = mediaMetadata.extras != null
                    ? mediaMetadata.extras.getString("radioArtist", "")
                    : "";

            String title = mediaMetadata.extras != null
                    ? mediaMetadata.extras.getString("radioTitle", "")
                    : "";

            // Format: "Artist - Song" or fallback to title or station name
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

            setTextIfChanged(playerMediaTitleLabel, mainTitle);
            setTextIfChanged(playerArtistNameLabel, stationName);

            playerMediaTitleLabel.setVisibility(!TextUtils.isEmpty(mainTitle) ? View.VISIBLE : View.GONE);
            playerArtistNameLabel.setVisibility(!TextUtils.isEmpty(stationName) ? View.VISIBLE : View.GONE);

            updateArtistAlbumLine(mediaMetadata);
            return;
        }

        setTextIfChanged(playerMediaTitleLabel,
                Preferences.getTrackNumberVisible()
                        && mediaMetadata.trackNumber != null
                        && !String.valueOf(mediaMetadata.trackNumber).isEmpty()
                                ? String.format("%02d", mediaMetadata.trackNumber) + ". "
                                        + String.valueOf(mediaMetadata.title)
                                : String.valueOf(mediaMetadata.title));
        playerMediaTitleLabel.setVisibility(
                mediaMetadata.title != null && !Objects.equals(mediaMetadata.title, "") ? View.VISIBLE : View.GONE);

        // A song's line ("Artist · Album") is built by updateArtistAlbumLine; setting the plain artist
        // here would overwrite it on every position update.
        boolean music = mediaMetadata.extras == null
                || Constants.MEDIA_TYPE_MUSIC.equals(mediaMetadata.extras.getString("type", Constants.MEDIA_TYPE_MUSIC));
        if (!music) {
            setTextIfChanged(playerArtistNameLabel,
                    mediaMetadata.artist != null
                            ? String.valueOf(mediaMetadata.artist)
                            : "");
            playerArtistNameLabel.setVisibility(
                    (mediaMetadata.artist != null && !Objects.equals(mediaMetadata.artist, ""))
                            || mediaMetadata.extras != null
                                    && Objects.equals(mediaMetadata.extras.getString("type"), Constants.MEDIA_TYPE_RADIO)
                                    && mediaMetadata.extras.getString("uri") != null
                                            ? View.VISIBLE
                                            : View.GONE);
        }

        updateArtistAlbumLine(mediaMetadata);
    }

    private void setTextIfChanged(TextView label, CharSequence text) {
        // Remote position updates arrive every second: do not redo the layout of a label that did not change.
        if (!TextUtils.equals(label.getText(), text)) label.setText(text);
    }

    private void setMediaInfo(MediaMetadata mediaMetadata) {
        if (bind == null || (com.gesaracino.cithara.lan.LanRemoteSession.isActive() && !renderingRemote)) return;
        boolean isLocal = !com.gesaracino.cithara.lan.LanRemoteSession.isActive() && MusicUtil.isCurrentTrackLocal(getBrowser());

        if (mediaMetadata.extras != null) {
            String extension = mediaMetadata.extras.getString("suffix", getString(R.string.player_unknown_format));
            int rawBitrate = mediaMetadata.extras.getInt("bitrate", 0);

            formatExtension = PlayerFormatLabel.extension(extension);
            formatBitrate = PlayerFormatLabel.bitrate(rawBitrate);
            renderFormatChip();
        }

        if (!isLocal) {
            setMediaFormatFromFileReturnedByServer();
        }

        trackInfoMetadata = mediaMetadata;
        // Tapping the format opens the track info.
        playerMediaExtension.setOnClickListener(v -> {
            if (trackInfoMetadata == null || activity == null) return;
            TrackInfoDialog dialog = new TrackInfoDialog(trackInfoMetadata);
            dialog.show(activity.getSupportFragmentManager(), null);
        });
    }

    private void renderFormatChip() {
        if (playerMediaExtension == null) return;
        String label = PlayerFormatLabel.build(formatExtension, formatBitrate, Preferences.getBitrateVisible());
        playerMediaExtension.setText(label);
        playerMediaExtension.setContentDescription(getString(R.string.player_format_chip_description, label));
    }

    private MediaBrowser getBrowser() {
        if (mediaBrowserListenableFuture == null || !mediaBrowserListenableFuture.isDone()) return null;
        try {
            return mediaBrowserListenableFuture.get();
        } catch (Exception e) {
            Log.e(TAG, "Unable to resolve media browser", e);
            return null;
        }
    }

    private void setMediaFormatFromFileReturnedByServer() {
        if (com.gesaracino.cithara.lan.LanRemoteSession.isActive()) return;
        if (playerMediaExtension == null) return;

        MediaBrowser browser = getBrowser();
        // Guard against local files here too: onTracksChanged also calls this, and a local
        // file's format comes from its metadata in setMediaInfo, not the decoder label.
        if (MusicUtil.isCurrentTrackLocal(browser)) return;

        Format format = MusicUtil.getCurrentAudioFormat(browser);
        if (format == null) return;

        // A renderer's unknown format says nothing about the stream, and it carries no bitrate.
        boolean renderer = UpnpPlayer.FORMAT_ID.equals(format.id);
        if (renderer && MimeTypes.AUDIO_UNKNOWN.equals(format.sampleMimeType)) return;

        String actual = MusicUtil.audioFormatLabel(format.sampleMimeType);
        // A renderer plays the server's file, not a transcoded download.
        String original = renderer
                ? MusicUtil.sourceSuffix(browser.getMediaMetadata().extras)
                : MusicUtil.getCurrentOriginalSuffix(browser);
        boolean transcoded = MusicUtil.isTranscodedFormat(actual, original);

        if (actual != null && !actual.isEmpty()) {
            formatExtension = PlayerFormatLabel.extension(transcoded
                    ? actual + " (" + getString(R.string.player_transcoding) + ")"
                    : actual);
        }

        if (Objects.equals(browser.getMediaMetadata().extras.getString("type"), Constants.MEDIA_TYPE_RADIO)) {
            formatBitrate = PlayerFormatLabel.bitrate(format.bitrate / 1000);
        } else if (format.bitrate != Format.NO_VALUE && format.bitrate > 0) {
            if (transcoded) {
                formatBitrate = PlayerFormatLabel.bitrate(format.bitrate / 1000);
            }
        } else if (transcoded) {
            String targetBitrate = MusicUtil.getBitratePreference();
            formatBitrate = !targetBitrate.equals("0") ? targetBitrate + " kbps" : null;
        }

        renderFormatChip();
    }

    /**
     * The line under the title of a song: "Artist · Album". The artist opens the artist page; the
     * album, underlined in the accent color, opens the album page, and holding it copies the album
     * link. Radio and podcasts keep a plain line. Screen readers get "Go to artist" and "Go to
     * album" as actions of the line, so the touch handler needs no performClick.
     */
    @SuppressLint("ClickableViewAccessibility")
    private void updateArtistAlbumLine(MediaMetadata mediaMetadata) {
        TextView label = playerArtistNameLabel;
        if (label == null) return;

        String mediaType = mediaMetadata.extras != null
                ? mediaMetadata.extras.getString("type", Constants.MEDIA_TYPE_MUSIC)
                : Constants.MEDIA_TYPE_MUSIC;
        boolean music = Constants.MEDIA_TYPE_MUSIC.equals(mediaType);
        String artistId = mediaMetadata.extras != null ? mediaMetadata.extras.getString("artistId") : null;
        String albumId = mediaMetadata.extras != null ? mediaMetadata.extras.getString("albumId") : null;
        String artist = mediaMetadata.artist != null ? mediaMetadata.artist.toString() : "";
        String album = mediaMetadata.albumTitle != null ? mediaMetadata.albumTitle.toString() : "";

        // Remote position updates arrive every second: rebuild the line only when the song changes.
        String key = mediaType + "|" + artistId + "|" + albumId + "|" + artist + "|" + album;
        if (key.equals(label.getTag(R.id.player_artist_album_line))) return;
        label.setTag(R.id.player_artist_album_line, key);
        clearArtistAlbumActions(label);

        if (!music) {
            label.setOnTouchListener(null);
            return;
        }

        AssetLinkUtil.AssetLink artistLink = !artist.isEmpty() && !TextUtils.isEmpty(artistId)
                ? AssetLinkUtil.buildAssetLink(AssetLinkUtil.TYPE_ARTIST, artistId, artist) : null;
        AssetLinkUtil.AssetLink albumLink = !album.isEmpty() && !TextUtils.isEmpty(albumId)
                ? AssetLinkUtil.buildAssetLink(AssetLinkUtil.TYPE_ALBUM, albumId) : null;

        SpannableStringBuilder line = new SpannableStringBuilder(artist);
        if (artistLink != null) {
            line.setSpan(new LineLinkSpan(false, () -> activity.openAssetLink(artistLink, true), null),
                    0, line.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            artistLineArtistAction = ViewCompat.addAccessibilityAction(label,
                    getString(R.string.song_bottom_sheet_go_to_artist), (view, arguments) -> {
                        activity.openAssetLink(artistLink, true);
                        return true;
                    });
        }
        if (albumLink != null) {
            if (line.length() > 0) line.append(" · ");
            int albumStart = line.length();
            line.append(album);
            line.setSpan(new LineLinkSpan(true, () -> activity.openAssetLink(albumLink, true),
                            () -> copyAlbumLink(albumLink, album)),
                    albumStart, line.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            artistLineAlbumAction = ViewCompat.addAccessibilityAction(label,
                    getString(R.string.song_bottom_sheet_go_to_album), (view, arguments) -> {
                        activity.openAssetLink(albumLink, true);
                        return true;
                    });
        }

        label.setText(line);
        label.setVisibility(line.length() > 0 ? View.VISIBLE : View.GONE);
        label.setOnTouchListener(artistLink != null || albumLink != null ? artistLineTouchListener : null);
    }

    private void clearArtistAlbumActions(TextView label) {
        if (artistLineArtistAction != View.NO_ID) ViewCompat.removeAccessibilityAction(label, artistLineArtistAction);
        if (artistLineAlbumAction != View.NO_ID) ViewCompat.removeAccessibilityAction(label, artistLineAlbumAction);
        artistLineArtistAction = View.NO_ID;
        artistLineAlbumAction = View.NO_ID;
    }

    private void copyAlbumLink(AssetLinkUtil.AssetLink albumLink, String album) {
        AssetLinkUtil.copyToClipboard(requireContext(), albumLink);
        ActionFeedback.show(getActivity(), getString(R.string.asset_link_copied_toast, album));
    }

    /**
     * Taps and long presses on the artist line, sent to the part of the line under the finger. A
     * plain touch handler rather than a movement method, so the line still ends in "…" when long.
     */
    @SuppressLint("ClickableViewAccessibility")
    private void initArtistAlbumLine() {
        GestureDetector gestures = new GestureDetector(requireContext(), new GestureDetector.SimpleOnGestureListener() {
            @Override
            public boolean onDown(@NonNull MotionEvent e) {
                return lineLinkAt(e) != null;
            }

            @Override
            public boolean onSingleTapUp(@NonNull MotionEvent e) {
                LineLinkSpan span = lineLinkAt(e);
                if (span == null) return false;
                playerArtistNameLabel.playSoundEffect(SoundEffectConstants.CLICK);
                span.onClick(playerArtistNameLabel);
                return true;
            }

            @Override
            public void onLongPress(@NonNull MotionEvent e) {
                LineLinkSpan span = lineLinkAt(e);
                if (span == null || span.onLongClick == null) return;
                playerArtistNameLabel.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
                span.onLongClick.run();
            }
        });
        artistLineTouchListener = (view, event) -> gestures.onTouchEvent(event);
    }

    @Nullable
    private LineLinkSpan lineLinkAt(MotionEvent e) {
        TextView label = playerArtistNameLabel;
        Layout layout = label != null ? label.getLayout() : null;
        if (layout == null || !(label.getText() instanceof Spanned)) return null;
        int x = (int) e.getX() - label.getTotalPaddingLeft() + label.getScrollX();
        int y = (int) e.getY() - label.getTotalPaddingTop() + label.getScrollY();
        int line = layout.getLineForVertical(y);
        if (x < layout.getLineLeft(line) || x > layout.getLineRight(line)) return null;
        int offset = layout.getOffsetForHorizontal(line, x);
        LineLinkSpan[] spans = ((Spanned) label.getText()).getSpans(offset, offset, LineLinkSpan.class);
        return spans.length > 0 ? spans[0] : null;
    }

    /** One tappable part of the artist line. Only the album is drawn as a link. */
    private final class LineLinkSpan extends ClickableSpan {
        private final boolean drawnAsLink;
        private final Runnable onTap;
        @Nullable private final Runnable onLongClick;

        LineLinkSpan(boolean drawnAsLink, Runnable onTap, @Nullable Runnable onLongClick) {
            this.drawnAsLink = drawnAsLink;
            this.onTap = onTap;
            this.onLongClick = onLongClick;
        }

        @Override
        public void onClick(@NonNull View widget) {
            onTap.run();
        }

        @Override
        public void updateDrawState(@NonNull TextPaint paint) {
            if (!drawnAsLink) return; // the artist keeps the line's own color, without underline
            paint.setColor(MaterialColors.getColor(playerArtistNameLabel, androidx.appcompat.R.attr.colorPrimary));
            paint.setUnderlineText(true);
        }
    }

    private void setMediaControllerUI(MediaBrowser mediaBrowser) {
        if (bind == null || com.gesaracino.cithara.lan.LanRemoteSession.isActive()) return;
        initPlaybackSpeedButton(mediaBrowser);

        if (mediaBrowser.getMediaMetadata().extras != null) {
            switch (mediaBrowser.getMediaMetadata().extras.getString("type", Constants.MEDIA_TYPE_MUSIC)) {
                case Constants.MEDIA_TYPE_PODCAST:
                    bind.nowPlayingMediaControllerView.setShowShuffleButton(false);
                    bind.nowPlayingMediaControllerView.setShowRewindButton(true);
                    bind.nowPlayingMediaControllerView.setShowPreviousButton(false);
                    bind.nowPlayingMediaControllerView.setShowNextButton(false);
                    bind.nowPlayingMediaControllerView.setShowFastForwardButton(true);
                    bind.nowPlayingMediaControllerView.setRepeatToggleModes(RepeatModeUtil.REPEAT_TOGGLE_MODE_NONE);
                    playbackSpeedButton.setVisibility(View.VISIBLE);
                    skipSilenceToggleButton.setVisibility(View.VISIBLE);
                    setPlayingMediaType(Constants.MEDIA_TYPE_PODCAST);
                    setLikeChipsVisible(false);
                    setSongActionChipsVisible(true);
                    setPlaybackParameters(mediaBrowser);
                    break;
                case Constants.MEDIA_TYPE_RADIO:
                    bind.nowPlayingMediaControllerView.setShowShuffleButton(false);
                    bind.nowPlayingMediaControllerView.setShowRewindButton(false);
                    bind.nowPlayingMediaControllerView.setShowPreviousButton(false);
                    bind.nowPlayingMediaControllerView.setShowNextButton(false);
                    bind.nowPlayingMediaControllerView.setShowFastForwardButton(false);
                    bind.nowPlayingMediaControllerView.setRepeatToggleModes(RepeatModeUtil.REPEAT_TOGGLE_MODE_NONE);
                    playbackSpeedButton.setVisibility(View.GONE);
                    skipSilenceToggleButton.setVisibility(View.GONE);
                    setPlayingMediaType(Constants.MEDIA_TYPE_RADIO);
                    setLikeChipsVisible(false);
                    setSongActionChipsVisible(false);
                    // No saved speed on a station: the service keeps radio at 1.0x (PlayerChoiceGate).
                    break;
                case Constants.MEDIA_TYPE_MUSIC:
                default:
                    bind.nowPlayingMediaControllerView.setShowShuffleButton(true);
                    bind.nowPlayingMediaControllerView.setShowRewindButton(false);
                    bind.nowPlayingMediaControllerView.setShowPreviousButton(true);
                    bind.nowPlayingMediaControllerView.setShowNextButton(true);
                    bind.nowPlayingMediaControllerView.setShowFastForwardButton(false);
                    bind.nowPlayingMediaControllerView.setRepeatToggleModes(
                            RepeatModeUtil.REPEAT_TOGGLE_MODE_ALL | RepeatModeUtil.REPEAT_TOGGLE_MODE_ONE);
                    playbackSpeedButton.setVisibility(View.VISIBLE);
                    skipSilenceToggleButton.setVisibility(View.GONE);
                    setPlayingMediaType(Constants.MEDIA_TYPE_MUSIC);
                    setLikeChipsVisible(true);
                    setSongActionChipsVisible(true);
                    setPlaybackParameters(mediaBrowser);
                    break;
            }
        } else {
            // No extras: the switch default above maps an absent type to music.
            setPlayingMediaType(Constants.MEDIA_TYPE_MUSIC);
        }
    }

    // -------------------------------------------------------------------------
    // Sleep timer
    // -------------------------------------------------------------------------

    /**
     * Wire up the sleep timer button click listener and connect the
     * {@link SleepTimerManager} tick callback so that:
     * - the countdown label refreshes every second, and
     * - the player pauses automatically when the timer expires.
     */
    private void initSleepTimerButton(MediaBrowser mediaBrowser) {
        sleepTimerButton.setOnClickListener(v -> {
            if (requireActivity().getSupportFragmentManager().findFragmentByTag(SleepTimerDialog.TAG) != null) return;
            SleepTimerDialog dialog = new SleepTimerDialog();
            dialog.setSleepTimerListener(new SleepTimerDialog.SleepTimerListener() {
                @Override
                public void onTimerSet(int minutes) {
                    if (com.gesaracino.cithara.lan.LanRemoteSession.isActive()) { com.gesaracino.cithara.lan.LanRemoteSession.sleepTimer("minutes", minutes); return; }
                    SleepTimerManager.getInstance().startTimer(minutes);
                    connectSleepTimerTick(mediaBrowser);
                }

                @Override
                public void onTimerCancelled() {
                    if (com.gesaracino.cithara.lan.LanRemoteSession.isActive()) { com.gesaracino.cithara.lan.LanRemoteSession.sleepTimer("cancel", 0); return; }
                    SleepTimerManager.getInstance().cancelTimer();
                    updateSleepTimerUI();
                }

                @Override
                public void onEndOfTrackSet() {
                    if (com.gesaracino.cithara.lan.LanRemoteSession.isActive()) { com.gesaracino.cithara.lan.LanRemoteSession.sleepTimer("end", 0); return; }
                    SleepTimerManager.getInstance().startEndOfTrack();
                    connectSleepTimerTick(mediaBrowser);
                }
            });
            dialog.show(requireActivity().getSupportFragmentManager(), SleepTimerDialog.TAG);
        });

        connectSleepTimerTick(mediaBrowser);
    }

    /**
     * (Re-)registers the UI tick listener with {@link SleepTimerManager}.
     * Called on first bind and whenever the fragment reconnects after rotation.
     * Fade-out and pause are now handled by BaseMediaService via its own
     * ServiceActionListener — this callback only refreshes the UI label.
     */
    private void connectSleepTimerTick(MediaBrowser mediaBrowser) {
        SleepTimerManager.getInstance().setTickListener(expired -> updateSleepTimerUI());
    }

    /**
     * Refreshes the sleep timer button tint and the countdown label to
     * reflect the current timer state. Safe to call from any thread because
     * {@link SleepTimerManager} always invokes the tick listener on the
     * main thread.
     */
    private void updateSleepTimerUI() {
        if (sleepTimerButton == null)
            return;

        boolean remote = com.gesaracino.cithara.lan.LanRemoteSession.isActive();
        com.gesaracino.cithara.lan.LanRemoteState remoteState = com.gesaracino.cithara.lan.LanRemoteSession.current();
        boolean active = remote ? remoteState.getTimerActive() : SleepTimerManager.getInstance().isActive();

        if (active) {
            boolean isEndOfTrack = remote ? remoteState.getTimerEndOfTrack() : SleepTimerManager.getInstance().isEndOfTrack();
            String label = isEndOfTrack
                    ? getString(R.string.sleep_timer_end_of_track_label)
                    : remote ? remoteState.getTimerRemaining() : SleepTimerManager.getInstance().getRemainingFormatted();
            // While a timer runs, the tab shows the time left in place of its name, in the accent color.
            sleepTimerButton.setText(label);
            sleepTimerButton.setContentDescription(getString(R.string.player_tab_timer) + ", " + label);
            tintTab(sleepTimerButton, com.google.android.material.R.attr.colorPrimary);
        } else {
            sleepTimerButton.setText(R.string.player_tab_timer);
            sleepTimerButton.setContentDescription(null);
            tintTab(sleepTimerButton, com.google.android.material.R.attr.colorOnSurface);
        }
    }

    private static void tintTab(MaterialButton tab, int colorAttr) {
        int color = com.google.android.material.color.MaterialColors.getColor(tab, colorAttr);
        tab.setTextColor(color);
        tab.setIconTint(ColorStateList.valueOf(color));
    }

    private void initCoverView() {
        // The cover is the only page: the lyrics are a sheet over the player.
        playerMediaCoverViewPager.setOrientation(ViewPager2.ORIENTATION_HORIZONTAL);
        playerMediaCoverViewPager.setAdapter(new PlayerControllerHorizontalPager(this));
        playerMediaCoverViewPager.setUserInputEnabled(false);
        playerMediaCoverViewPager.setNestedScrollingEnabled(false);
        if (playerMediaCoverViewPager.getChildCount() > 0) {
            playerMediaCoverViewPager.getChildAt(0).setNestedScrollingEnabled(false);
        }
    }

    public void updateQueueButtonTint(boolean isQueueActive) {
        if (playerOpenQueueButton == null)
            return;
        tintTab(playerOpenQueueButton, isQueueActive
                ? com.google.android.material.R.attr.colorPrimary
                : com.google.android.material.R.attr.colorOnSurface);
    }

    private void initMediaListenable() {
        playerBottomSheetViewModel.getLiveMedia().observe(getViewLifecycleOwner(), media -> {
            if (media != null) {
                if (com.gesaracino.cithara.lan.LanRemoteSession.isActive()
                        && !Objects.equals(media.getId(), com.gesaracino.cithara.lan.LanRemoteSession.current().getMediaId())) return;
                setLikeChipsEnabled(true);
                observePlayerRating(media.getId());
                observePlayerFavorite(media);
                Boolean savedFavorite = playerFavoriteState == null ? null : playerFavoriteState.getValue();
                chipLike.setChecked(com.gesaracino.cithara.library.favorites.SavedFavorite.resolve(FavoriteRegistry.Kind.SONG, media.getId(), savedFavorite, media.getStarred() != null));
                chipLike.setOnClickListener(v -> {
                    playerBottomSheetViewModel.setFavorite(requireContext(), media, !chipLike.isChecked(), OfflineNotice.likeTapped(getActivity(), chipLike.isChecked()));
                });
                // Holding Like stays a shortcut to the Rate chip's dialog.
                chipLike.setOnLongClickListener(v -> {
                    openRatingDialog();
                    return true;
                });

                // The bar and the Rate chip show only what the rating stream emits.
                renderRatingState(playerRatingState == null ? null : playerRatingState.getValue());

                songRatingBar.setOnRatingBarChangeListener(new RatingBar.OnRatingBarChangeListener() {
                    @Override
                    public void onRatingChanged(RatingBar ratingBar, float rating, boolean fromUser) {
                        if (fromUser && ratingBarVisible(true, playerMediaType)) {
                            RatingTarget target = playerRatingTarget;
                            String itemId = playerRatingSongId;
                            ratingViewModel.rate(target, RatingItemType.SONG, itemId, (int) rating, saved -> {
                                if (!saved && bind != null && Objects.equals(playerRatingTarget, target)
                                        && Objects.equals(playerRatingSongId, itemId)
                                        && Objects.equals(target, ratingViewModel.captureRatingTarget())) {
                                    renderRatingState(playerRatingState == null ? null : playerRatingState.getValue());
                                }
                            });
                        }
                    }
                });

                if (getActivity() != null) {
                    playerBottomSheetViewModel.refreshMediaInfo(requireActivity(), media);
                }
            }
        });
    }

    private void setupCopyTextOnLongTap(TextView textView) {
        if (textView == null) return;
        textView.setOnLongClickListener(v -> {
            CharSequence text = textView.getText();
            if (!TextUtils.isEmpty(text)) {
                ClipboardManager clipboardManager = (ClipboardManager) requireContext().getSystemService(Context.CLIPBOARD_SERVICE);
                ClipData clipData = ClipData.newPlainText(getString(R.string.app_name), text);
                clipboardManager.setPrimaryClip(clipData);
                ActionFeedback.show(getActivity(), getString(R.string.asset_link_copied_toast, text));
            }
            return true;
        });
    }

    private void initPlaybackSpeedButton(MediaBrowser mediaBrowser) {
        playbackSpeedButton.setOnClickListener(view -> {
            PlaybackSpeedDialog dialog = new PlaybackSpeedDialog();
            dialog.setPlaybackSpeedListener(speed -> {
                applyPlaybackSpeed(speed);
            });
            dialog.show(requireActivity().getSupportFragmentManager(), null);
        });

        skipSilenceToggleButton.setOnClickListener(view -> {
            // The button has already toggled when its click listener runs: store what it shows now.
            Preferences.setSkipSilenceMode(skipSilenceToggleButton.isChecked());
        });
    }

    /** The rating dialog of the song on screen: the Rate chip's tap and the long press on Like. */
    private void openRatingDialog() {
        var song = playerBottomSheetViewModel.getLiveMedia().getValue();
        if (song == null) return;
        Bundle bundle = new Bundle();
        bundle.putParcelable(Constants.TRACK_OBJECT, song);
        RatingDialog dialog = new RatingDialog();
        dialog.setArguments(bundle);
        dialog.show(requireActivity().getSupportFragmentManager(), null);
    }

    /** "Rate" with an outlined star, or "★ 4" with a filled one when the song has stars. */
    private void renderRateChip(Integer rating) {
        if (chipRate == null) return;
        Integer stars = RateChipState.stars(rating);
        chipRate.setText(RateChipState.label(rating, getString(R.string.song_bottom_sheet_rate), getString(R.string.player_action_rated)));
        chipRate.setContentDescription(stars == null
                ? getString(R.string.song_bottom_sheet_rate)
                : getResources().getQuantityString(R.plurals.player_action_rated_description, stars, stars));
        chipRate.setChipIconResource(stars == null ? R.drawable.ic_star_outlined : R.drawable.ic_star);
    }

    private void renderRatingState(RatingState state) {
        if (songRatingBar == null) return;
        // A value of another server generation is never shown.
        boolean sameGeneration = Objects.equals(playerRatingTarget, ratingViewModel.captureRatingTarget());
        if (!sameGeneration) state = null;
        // With no Room row, the shown song's own value (queue copy offline, fresh answer online).
        Integer fallback = null;
        Child shown = playerBottomSheetViewModel.getLiveMedia().getValue();
        if (sameGeneration && state == null && shown != null && Objects.equals(shown.getId(), playerRatingSongId)) {
            fallback = shown.getUserRating();
        }
        var display = RatingPresentation.resolve(state, fallback);
        songRatingBar.setRating(display.getStars());
        renderRateChip(display.getStars());
        if (ratingPendingText != null) {
            ratingPendingText.setText(display.getLabel());
            ratingPendingText.setVisibility(display.getPending() ? View.VISIBLE : View.GONE);
        }
    }

    private void observePlayerFavorite(Child media) {
        if (Objects.equals(playerFavoriteSongId, media.getId())) return;
        if (playerFavoriteState != null && playerFavoriteObserver != null) playerFavoriteState.removeObserver(playerFavoriteObserver);
        playerFavoriteSongId = media.getId();
        playerFavoriteState = com.gesaracino.cithara.library.favorites.SavedFavorite.observe(FavoriteRegistry.Kind.SONG, media.getId());
        playerFavoriteObserver = saved -> {
            Child current = playerBottomSheetViewModel.getLiveMedia().getValue();
            if (current != null && Objects.equals(playerFavoriteSongId, current.getId()) && chipLike != null) {
                chipLike.setChecked(com.gesaracino.cithara.library.favorites.SavedFavorite.resolve(
                        FavoriteRegistry.Kind.SONG, current.getId(), saved, current.getStarred() != null));
            }
        };
        playerFavoriteState.observe(getViewLifecycleOwner(), playerFavoriteObserver);
    }

    private void observePlayerRating(String songId) {
        RatingTarget target = ratingViewModel.captureRatingTarget();
        if (Objects.equals(playerRatingTarget, target) && Objects.equals(playerRatingSongId, songId)) return;
        if (playerRatingState != null && playerRatingObserver != null) playerRatingState.removeObserver(playerRatingObserver);
        playerRatingTarget = target;
        playerRatingSongId = songId;
        playerRatingState = null;
        playerRatingObserver = null;
        // The new song shows no stars until its stream emits.
        renderRatingState(null);
        if (target == null || getViewLifecycleOwner().getLifecycle().getCurrentState() == androidx.lifecycle.Lifecycle.State.DESTROYED) return;
        playerRatingState = ratingViewModel.observeRating(target, RatingItemType.SONG, songId);
        playerRatingObserver = state -> {
            if (Objects.equals(playerRatingTarget, target) && Objects.equals(playerRatingSongId, songId)) {
                renderRatingState(state);
            }
        };
        playerRatingState.observe(getViewLifecycleOwner(), playerRatingObserver);
    }

    /** Like and Rate are about a song of the library: they go together (not for a podcast or a station). */
    private void setLikeChipsVisible(boolean visible) {
        int visibility = visible ? View.VISIBLE : View.GONE;
        chipLike.setVisibility(visibility);
        chipRate.setVisibility(visibility);
    }

    private void setLikeChipsEnabled(boolean enabled) {
        chipLike.setEnabled(enabled);
        chipRate.setEnabled(enabled);
    }

    private void openAddToPlaylistDialog() {
        var song = playerBottomSheetViewModel.getLiveMedia().getValue();
        if (song != null) {
            Bundle bundle = new Bundle();
            bundle.putParcelableArrayList(Constants.TRACKS_OBJECT, new ArrayList<>(Collections.singletonList(song)));
            PlaylistChooserDialog dialog = new PlaylistChooserDialog();
            dialog.setArguments(bundle);
            dialog.show(requireActivity().getSupportFragmentManager(), null);
        }
    }

    // What the four buttons over the cover did, now behind the chips of the same name.
    private void downloadCurrentSong() {
        var song = playerBottomSheetViewModel.getLiveMedia().getValue();
        if (song == null) return;
        if (com.gesaracino.cithara.util.LockedPrompt.downloadBlocked()) return;
        DownloadUtil.download(requireContext(), Collections.singletonList(song), null, null);
        ActionFeedback.downloading(getActivity(), 1);
    }

    private void startInstantMix() {
        var song = playerBottomSheetViewModel.getLiveMedia().getValue();
        if (song == null) return;
        // Said at every tap, also while a mix is already being generated, so a tap is never silent.
        ActionFeedback.show(getActivity(), R.string.bottom_sheet_generating_instant_mix);
        LiveData<InstantMixResult> outcome = playerBottomSheetViewModel.startInstantMix(song);
        if (outcome == null) return;
        // A result that ends after the player view is gone has no observer: nothing is inserted or said.
        outcome.observe(getViewLifecycleOwner(), new Observer<InstantMixResult>() {
            @Override
            public void onChanged(InstantMixResult result) {
                outcome.removeObserver(this);
                if (result instanceof InstantMixResult.Insert) {
                    InstantMixResult.Insert insert = (InstantMixResult.Insert) result;
                    MediaManager.enqueue(mediaBrowserListenableFuture, insert.getSongs(), true);
                    ActionFeedback.queued(getActivity(), insert.getCount(), false);
                } else {
                    ActionFeedback.show(getActivity(), ((InstantMixResult.Say) result).getMessage());
                }
            }
        });
    }

    /** A radio station is not a song: it cannot be downloaded, added to a playlist or mixed. */
    private void setSongActionChipsVisible(boolean visible) {
        int visibility = visible ? View.VISIBLE : View.GONE;
        chipDownload.setVisibility(visibility);
        chipAddToPlaylist.setVisibility(visibility);
        chipInstantMix.setVisibility(visibility);
    }

    /** Shows the chips that depend on a setting: the equalizer when the built-in one is selected, the LAN device when it is offered. */
    private void updateConditionalChips() {
        if (chipEqualizer != null) {
            chipEqualizer.setVisibility(Preferences.getSelectedEqualizer() == 1 ? View.VISIBLE : View.GONE);
        }
        if (chipLan != null) {
            chipLan.setVisibility(com.gesaracino.cithara.lan.LanDevicePicker.isOffered() ? View.VISIBLE : View.GONE);
        }
    }

    private void navigateToEqualizerFragment() {
        if (com.gesaracino.cithara.lan.LanRemoteSession.isActive()) {
            ActionFeedback.show(getActivity(), R.string.lan_receiver_audio_settings);
            return;
        }
        NavController navController = NavHostFragment.findNavController(this);
        NavOptions navOptions = new NavOptions.Builder()
                .setLaunchSingleTop(true)
                .setPopUpTo(R.id.equalizerFragment, true)
                .build();
        navController.navigate(R.id.equalizerFragment, null, navOptions);
        if (activity != null)
            activity.collapseBottomSheetDelayed();
    }

    /**
     * The star bar (and its tap) is allowed only with the setting on and a known library song playing: the type
     * must be exactly music. An unknown type (null, e.g. after the view was rebuilt and before the media browser
     * reconnects) is not music, so the bar stays hidden and no rating is queued for a station or episode id.
     */
    static boolean ratingBarVisible(boolean settingOn, @Nullable String mediaType) {
        return settingOn && Constants.MEDIA_TYPE_MUSIC.equals(mediaType);
    }

    /** Remembers the type of the playing item and re-evaluates the bar. */
    private void setPlayingMediaType(@Nullable String mediaType) {
        playerMediaType = mediaType;
        checkAndSetRatingContainerVisibility();
    }

    private void checkAndSetRatingContainerVisibility() {
        if (ratingContainer == null)
            return;

        ratingContainer.setVisibility(ratingBarVisible(Preferences.showItemStarRating(), playerMediaType) ? View.VISIBLE : View.GONE);
    }

    private void setPlaybackParameters(MediaBrowser mediaBrowser) {
        float currentSpeed = Preferences.getPlaybackSpeed();
        boolean skipSilence = Preferences.isSkipSilenceMode();

        mediaBrowser.setPlaybackParameters(getPlaybackParameters(currentSpeed));
        playbackSpeedButton.setText(getString(R.string.player_playback_speed, currentSpeed));

        // The service applies the stored setting to its player (SkipSilenceGate); the button only shows it.
        skipSilenceToggleButton.setChecked(skipSilence);
    }

    private void resetPlaybackParameters(MediaBrowser mediaBrowser) {
        mediaBrowser.setPlaybackParameters(getPlaybackParameters(1.0f));
        // TODO Resettare lo skip del silenzio
    }

    private void applyPlaybackSpeed(float speed) {
        playbackSpeedButton.setText(getString(R.string.player_playback_speed, speed));
        if (com.gesaracino.cithara.lan.LanRemoteSession.isActive()) {
            com.gesaracino.cithara.lan.LanRemoteSession.playbackParameters(speed, getPlaybackParameters(speed).pitch);
            return;
        }

        if (mediaBrowserListenableFuture == null) {
            return;
        }

        mediaBrowserListenableFuture.addListener(() -> {
            try {
                MediaBrowser mediaBrowser = mediaBrowserListenableFuture.get();
                mediaBrowser.setPlaybackParameters(getPlaybackParameters(speed));
            } catch (Exception e) {
                Log.e(TAG, "Error applying playback speed", e);
            }
        }, MoreExecutors.directExecutor());
    }

    private PlaybackParameters getPlaybackParameters(float speed) {
        float pitch = com.gesaracino.cithara.service.PlaybackPitch.INSTANCE.forSpeed(
                speed,
                Preferences.isPlaybackSpeedPitchEnabled(),
                Preferences.isPlaybackSpeedManualPitchEnabled(),
                Preferences.getPlaybackSpeedManualPitch());
        return new PlaybackParameters(speed, pitch);
    }

    private final ServiceConnection serviceConnection = new ServiceConnection() {
        @Override
        public void onServiceConnected(ComponentName name, IBinder service) {
            mediaServiceBinder = (MediaService.LocalBinder) service;
            isServiceBound = true;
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

    @Override
    public void onResume() {
        super.onResume();
        bindMediaService();
    }

    @Override
    public void onPause() {
        super.onPause();
        if (isServiceBound) {
            requireActivity().unbindService(serviceConnection);
            isServiceBound = false;
        }
    }
}
