package com.gesaracino.cithara.repository;

import android.content.Context;
import android.net.Uri;
import android.os.Bundle;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.OptIn;
import androidx.media3.common.MediaItem;
import androidx.media3.common.MediaMetadata;
import androidx.media3.common.util.Log;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.session.LibraryResult;
import androidx.media3.session.MediaConstants;
import androidx.media3.session.SessionError;

import com.gesaracino.cithara.App;
import com.gesaracino.cithara.BuildConfig;
import com.gesaracino.cithara.R;
import com.gesaracino.cithara.core.network.NetworkGraph;
import com.gesaracino.cithara.core.search.SavedSearch;
import com.gesaracino.cithara.database.AppDatabase;
import com.gesaracino.cithara.database.dao.ChronologyDao;
import com.gesaracino.cithara.database.dao.SessionMediaItemDao;
import com.gesaracino.cithara.model.Chronology;
import com.gesaracino.cithara.model.Download;
import com.gesaracino.cithara.model.InternetRadioStationCache;
import com.gesaracino.cithara.model.SessionMediaItem;
import com.gesaracino.cithara.provider.AlbumArtContentProvider;
import com.gesaracino.cithara.subsonic.base.ApiResponse;
import com.gesaracino.cithara.subsonic.models.AlbumID3;
import com.gesaracino.cithara.subsonic.models.AlbumWithSongsID3;
import com.gesaracino.cithara.subsonic.models.Artist;
import com.gesaracino.cithara.subsonic.models.ArtistID3;
import com.gesaracino.cithara.subsonic.models.Child;
import com.gesaracino.cithara.subsonic.models.Directory;
import com.gesaracino.cithara.subsonic.models.DiscTitle;
import com.gesaracino.cithara.subsonic.models.Index;
import com.gesaracino.cithara.subsonic.models.IndexID3;
import com.gesaracino.cithara.subsonic.models.InternetRadioStation;
import com.gesaracino.cithara.subsonic.models.MusicFolder;
import com.gesaracino.cithara.subsonic.models.Playlist;
import com.gesaracino.cithara.subsonic.models.PodcastEpisode;
import com.gesaracino.cithara.subsonic.models.SubsonicResponse;
import com.gesaracino.cithara.subsonic.models.Genre;
import com.gesaracino.cithara.library.radio.RadioCapabilities;
import com.gesaracino.cithara.subsonic.capability.AnswerEvidence;
import com.gesaracino.cithara.subsonic.capability.AnswerEvidenceClassifier;
import com.gesaracino.cithara.subsonic.capability.CapabilityState;
import com.gesaracino.cithara.subsonic.capability.OperationCapabilities;
import com.gesaracino.cithara.library.server.ActiveServer;
import com.gesaracino.cithara.subsonic.profile.Capabilities;
import com.gesaracino.cithara.subsonic.profile.ServerProfileStore;
import com.gesaracino.cithara.subsonic.protocol.ApiOutcome;
import com.gesaracino.cithara.subsonic.protocol.ApiOutcomeClassifier;
import com.gesaracino.cithara.util.AppLocale;
import com.gesaracino.cithara.util.CarGroupTitle;
import com.gesaracino.cithara.util.Constants;
import com.gesaracino.cithara.util.CarTrackSubtitle;
import com.gesaracino.cithara.util.ConstantsAA;
import com.gesaracino.cithara.util.MappingUtil;
import com.gesaracino.cithara.util.MusicUtil;
import com.gesaracino.cithara.util.Preferences;
import com.google.common.collect.ImmutableList;
import com.google.common.util.concurrent.Futures;
import com.google.common.util.concurrent.ListenableFuture;
import com.google.common.util.concurrent.MoreExecutors;
import com.google.common.util.concurrent.SettableFuture;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import java.util.stream.Collectors;

import retrofit2.Call;
import retrofit2.Callback;
import retrofit2.Response;

@UnstableApi
public class AutomotiveRepository {
    private final SessionMediaItemDao sessionMediaItemDao = AppDatabase.getInstance().sessionMediaItemDao();
    private final ChronologyDao chronologyDao = AppDatabase.getInstance().chronologyDao();

    private static final String TAG = "AutomotiveRepository";

    // The operation names as they go on the wire: the keys of the capability records, the same as the
    // phone repositories use (PodcastRepository), so one record serves both.
    private static final String OP_GET_NEWEST_PODCASTS = "getNewestPodcasts";
    private static final String OP_GET_INTERNET_RADIO_STATIONS = RadioCapabilities.LIST;

    public final InstantMixBuilder instantMixBuilder = new InstantMixBuilder(this);
    public final MadeForYouBuilder madeForYouBuilder = new MadeForYouBuilder(this);

    @Nullable
    private Capabilities capabilities;

    /** What is known of internet radio on the active server, by the phone's rules; opened on first use. */
    @Nullable
    private OperationCapabilities radioCapabilities;

    /** What the phone has saved of the active server's library: the car's answer while the server cannot be asked. */
    @NonNull
    private final CarSavedLibrary savedLibrary;

    /** Whether the server cannot be asked now: no network, or the server marked unreachable. */
    @NonNull
    private final BooleanSupplier offline;

    /** Whether the active server ignores the genre of getRandomSongs (a ServerPolicies rule, F-15): the shuffle asks getSongsByGenre. */
    @NonNull
    private final BooleanSupplier randomSongsIgnoreGenre;

    /** Production: the capabilities of the active server, opened on first use. */
    public AutomotiveRepository() {
        this(null, new RoomCarSavedLibrary(), AutomotiveRepository::isOfflineNow);
    }

    public AutomotiveRepository(@NonNull Capabilities capabilities) {
        this(capabilities, new RoomCarSavedLibrary(), AutomotiveRepository::isOfflineNow);
    }

    public AutomotiveRepository(@NonNull Capabilities capabilities, @NonNull OperationCapabilities radioCapabilities) {
        this(capabilities, radioCapabilities, new RoomCarSavedLibrary(), AutomotiveRepository::isOfflineNow);
    }

    public AutomotiveRepository(@Nullable Capabilities capabilities, @NonNull CarSavedLibrary savedLibrary, @NonNull BooleanSupplier offline) {
        this(capabilities, null, savedLibrary, offline);
    }

    public AutomotiveRepository(@Nullable Capabilities capabilities, @Nullable OperationCapabilities radioCapabilities,
                                @NonNull CarSavedLibrary savedLibrary, @NonNull BooleanSupplier offline) {
        this(capabilities, radioCapabilities, savedLibrary, offline,
                () -> SongRepository.genreSampleNeedsSongsByGenre(new ServerProfileStore(), ActiveServer.current()));
    }

    public AutomotiveRepository(@Nullable Capabilities capabilities, @Nullable OperationCapabilities radioCapabilities,
                                @NonNull CarSavedLibrary savedLibrary, @NonNull BooleanSupplier offline,
                                @NonNull BooleanSupplier randomSongsIgnoreGenre) {
        this.randomSongsIgnoreGenre = randomSongsIgnoreGenre;
        this.capabilities = capabilities;
        this.radioCapabilities = radioCapabilities;
        this.savedLibrary = savedLibrary;
        this.offline = offline;
    }

    private static boolean isOfflineNow() {
        try {
            return NetworkGraph.getOfflineMode().current();
        } catch (RuntimeException | LinkageError e) {
            // no network state to read (a unit test without the app): the server is asked
            return false;
        }
    }

    // ---- the saved library (OUX-3.05) -----------------------------------------------------------------

    /**
     * Offline, the saved library; online, the server's answer. When the server does not answer (it
     * threw, or answered with an error other than an unknown id or a refused sign-in), what is saved
     * stands in for it if there is any, else the failure goes on as it was. The saved lists are read
     * on a thread of their own and cut to what the car takes, like the server's.
     */
    private ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> savedOrServer(
            Callable<List<MediaItem>> saved,
            Supplier<ListenableFuture<LibraryResult<ImmutableList<MediaItem>>>> server) {
        if (offline.getAsBoolean()) {
            return runSaved(saved);
        }
        ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> asked;
        try {
            asked = server.get();
        } catch (RuntimeException e) {
            asked = Futures.immediateFailedFuture(e);
        }
        ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> recovered = Futures.catchingAsync(
                asked,
                Throwable.class,
                t -> orSaved(saved, null, t),
                MoreExecutors.directExecutor());
        return Futures.transformAsync(
                recovered,
                result -> {
                    int code = result.resultCode;
                    if (code == LibraryResult.RESULT_SUCCESS
                            || code == SessionError.ERROR_BAD_VALUE
                            || code == SessionError.ERROR_SESSION_AUTHENTICATION_EXPIRED) {
                        return Futures.immediateFuture(result);
                    }
                    return orSaved(saved, result, null);
                },
                MoreExecutors.directExecutor());
    }

    /** What is saved when there is some; otherwise the answer that failed, or its exception. */
    private ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> orSaved(
            Callable<List<MediaItem>> saved,
            @Nullable LibraryResult<ImmutableList<MediaItem>> failedAnswer,
            @Nullable Throwable failure) {
        return Futures.transformAsync(
                Futures.catching(runSaved(saved), Throwable.class, t -> null, MoreExecutors.directExecutor()),
                result -> {
                    if (result != null && result.value != null && !result.value.isEmpty()) {
                        return Futures.immediateFuture(result);
                    }
                    return failedAnswer != null
                            ? Futures.immediateFuture(failedAnswer)
                            : Futures.<LibraryResult<ImmutableList<MediaItem>>>immediateFailedFuture(failure);
                },
                MoreExecutors.directExecutor());
    }

    private ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> runSaved(Callable<List<MediaItem>> saved) {
        final SettableFuture<LibraryResult<ImmutableList<MediaItem>>> future = SettableFuture.create();
        // Any throw here must resolve the future, otherwise the Android Auto browse request hangs
        // forever with no error feedback.
        new Thread(() -> {
            try {
                future.set(LibraryResult.ofItemList(ImmutableList.copyOf(saved.call()), null));
            } catch (Exception e) {
                future.setException(e);
            }
        }).start();
        return future;
    }

    /** The active server's id, or null when there is none (then nothing is saved to show). */
    @Nullable
    private String savedServer() {
        return savedLibrary.activeServerId();
    }

    private List<MediaItem> savedAlbumItems(String prefix, String type, int size) {
        String server = savedServer();
        if (server == null) return new ArrayList<>();
        List<AlbumID3> albums = new ArrayList<>(savedLibrary.albums(server));
        boolean byArtist = "alphabeticalByArtist".equals(type);
        if (byArtist) {
            albums.sort((a, b) -> {
                int byName = nameOf(a.getArtist()).compareToIgnoreCase(nameOf(b.getArtist()));
                return byName != 0 ? byName : nameOf(a.getName()).compareToIgnoreCase(nameOf(b.getName()));
            });
        }
        List<MediaItem> items = new ArrayList<>();
        for (AlbumID3 album : albums.subList(0, Math.min(Math.min(size, ConstantsAA.MAX_ITEMS), albums.size()))) {
            // The by-artist view is titled by the artist, with the album under it, like the server's list
            items.add(createAlbum(
                    byArtist ? album.getArtist() : album.getName(),
                    byArtist ? album.getName() : album.getArtist(),
                    album.getGenre(),
                    prefix + album.getId(),
                    false,
                    album.getCoverArtId(),
                    byArtist ? CarGroupTitle.ofSortable(album.getArtist(), null)
                            : CarGroupTitle.ofSortable(album.getName(), album.getSortName())));
        }
        return items;
    }

    private static String nameOf(@Nullable String name) {
        return name == null ? "" : name;
    }

    private List<MediaItem> savedArtistItems(String prefix) {
        String server = savedServer();
        if (server == null) return new ArrayList<>();
        List<MediaItem> items = new ArrayList<>();
        for (ArtistID3 artist : savedLibrary.artists(server)) {
            if (items.size() >= ConstantsAA.MAX_ITEMS) break;
            items.add(createArtist(
                    artist.getName(),
                    prefix + artist.getId(),
                    Preferences.isAndroidAutoAlbumViewEnabled(),
                    artist.getCoverArtId(),
                    CarGroupTitle.ofSortable(artist.getName(), null)));
        }
        return items;
    }

    private List<MediaItem> savedStarredAlbumItems(String prefix) {
        String server = savedServer();
        if (server == null) return new ArrayList<>();
        List<MediaItem> items = new ArrayList<>();
        for (AlbumID3 album : savedLibrary.starredAlbums(server)) {
            if (items.size() >= ConstantsAA.MAX_ITEMS) break;
            items.add(createAlbum(album.getName(), album.getArtist(), album.getGenre(), prefix + album.getId(), false, album.getCoverArtId()));
        }
        return items;
    }

    private List<MediaItem> savedStarredArtistItems(String prefix) {
        String server = savedServer();
        if (server == null) return new ArrayList<>();
        List<ArtistID3> artists = new ArrayList<>(savedLibrary.starredArtists(server));
        artists = artists.subList(0, Math.min(ConstantsAA.MAX_ITEMS, artists.size()));
        artists.sort((a1, a2) -> nameOf(a1.getName()).compareToIgnoreCase(nameOf(a2.getName())));
        List<MediaItem> items = new ArrayList<>();
        for (ArtistID3 artist : artists) {
            items.add(createArtist(artist.getName(), prefix + artist.getId(), Preferences.isAndroidAutoAlbumViewEnabled(), artist.getCoverArtId()));
        }
        return items;
    }

    private List<MediaItem> savedStarredSongItems() {
        String server = savedServer();
        if (server == null) return new ArrayList<>();
        List<Child> songs = new ArrayList<>(savedLibrary.starredSongs(server));
        setChildrenMetadata(songs);
        songs = cutSongs(songs, Preferences.isAndroidAutoShuffleStarredTracksEnabled());
        return MappingUtil.mapMediaItems(songs, ConstantsAA.QUEUE_CACHED_SOURCE);
    }

    private List<MediaItem> savedPlaylistItems(String prefix) {
        String server = savedServer();
        if (server == null) return new ArrayList<>();
        List<Playlist> playlists = savedLibrary.playlists(server);
        List<MediaItem> items = new ArrayList<>();
        for (Playlist playlist : playlists.subList(0, Math.min(ConstantsAA.MAX_ITEMS, playlists.size()))) {
            items.add(createPlaylist(playlist, prefix));
        }
        return items;
    }

    private MediaItem createPlaylist(Playlist playlist, String prefix) {
        String coverId = playlist.getCoverArtId();
        Uri artworkUri = (coverId != null && !coverId.isEmpty())
                ? AlbumArtContentProvider.contentUri(coverId)
                : Uri.parse("android.resource://" + BuildConfig.APPLICATION_ID + "/" + R.drawable.ic_aa_playlist);

        MediaMetadata mediaMetadata = new MediaMetadata.Builder()
                .setTitle(playlist.getName())
                .setIsBrowsable(true)
                .setIsPlayable(false)
                .setMediaType(MediaMetadata.MEDIA_TYPE_PLAYLIST)
                .setArtworkUri(artworkUri)
                .build();

        return new MediaItem.Builder()
                .setMediaId(prefix + playlist.getId())
                .setMediaMetadata(mediaMetadata)
                .setUri("")
                .build();
    }

    private List<MediaItem> savedAlbumTrackItems(String albumId) {
        String server = savedServer();
        if (server == null) return new ArrayList<>();
        List<Child> tracks = new ArrayList<>(savedLibrary.albumTracks(server, albumId));
        if (tracks.isEmpty()) return new ArrayList<>();
        tracks = tracks.subList(0, Math.min(ConstantsAA.MAX_ITEMS, tracks.size()));
        setChildrenMetadata(tracks);
        List<MediaItem> items = MappingUtil.mapMediaItems(tracks, ConstantsAA.QUEUE_CACHED_SOURCE);
        setAlbumTrackSubtitles(tracks, tracks.get(0).getAlbumArtist(), items);
        setMultiDiscTitleGrouping(AppLocale.INSTANCE.localized(App.getContext()), null, items);
        return items;
    }

    private List<MediaItem> savedArtistAlbumItems(String prefix, String artistId) {
        String server = savedServer();
        if (server == null) return new ArrayList<>();
        List<MediaItem> items = new ArrayList<>();
        for (AlbumID3 album : savedLibrary.artistAlbums(server, artistId)) {
            items.add(createAlbum(album.getName(), album.getArtist(), album.getGenre(), prefix + album.getId(), false, album.getCoverArtId()));
        }
        return items;
    }

    private List<MediaItem> savedPlaylistSongItems(String playlistId) {
        String server = savedServer();
        if (server == null) return new ArrayList<>();
        List<Child> tracks = new ArrayList<>(savedLibrary.playlistSongs(server, playlistId));
        tracks = cutSongs(tracks, Preferences.isAndroidAutoShufflePlaylistsEnabled());
        setChildrenMetadata(tracks);
        return MappingUtil.mapMediaItems(tracks, ConstantsAA.QUEUE_CACHED_SOURCE);
    }

    /** The first songs the car takes, or a shuffled hundred when the setting says so, like the server's lists. */
    private static List<Child> cutSongs(List<Child> songs, boolean shuffle) {
        if (!shuffle) {
            return songs.subList(0, Math.min(ConstantsAA.MAX_ITEMS, songs.size()));
        }
        // A shuffled list is a mix: the minimum star rating setting applies. The plain list is in the user's order.
        MusicUtil.ratingFilter(songs);
        Collections.shuffle(songs);
        return songs.subList(0, Math.min(ConstantsAA.MAX_SHUFFLE_ITEMS, songs.size()));
    }

    /**
     * The song an instant mix or a Made for you mix starts from: a random one of those that pass the minimum
     * star rating. When none passes, any song of the album, because the mix needs an opener to start at all.
     */
    private static Child pickOpener(List<Child> songs, Random random) {
        List<Child> accepted = MusicUtil.ratingFiltered(songs);
        List<Child> from = accepted.isEmpty() ? songs : accepted;
        return from.get(random.nextInt(from.size()));
    }

    /**
     * The downloaded songs whose title, album or artist contains [query]: the car's search and voice
     * answer while the server cannot be asked (OUX-3.05). Songs only, all of which play from the phone.
     * The future fails when nothing was saved to read.
     */
    public ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> searchSaved(String query) {
        return runSaved(() -> {
            String server = savedServer();
            if (server == null || query.trim().isEmpty()) return new ArrayList<>();
            List<Child> songs = new ArrayList<>(savedLibrary.downloadedMatches(server, query, SavedSearch.RESULT_LIMIT));
            setChildrenMetadata(songs);
            return groupSearchResults(AppLocale.INSTANCE.localized(App.getContext()), new ArrayList<>(), new ArrayList<>(), MappingUtil.mapMediaItems(songs));
        });
    }

    /** The ids, among [songIds], that are completed downloads of the active server; empty when that cannot be read. */
    public Set<String> downloadedIds(List<String> songIds) {
        try {
            String server = savedServer();
            if (server == null || songIds.isEmpty()) return Collections.emptySet();
            return savedLibrary.downloadedIds(server, songIds);
        } catch (RuntimeException e) {
            // the marks are only a hint: the rows show without them
            return Collections.emptySet();
        }
    }

    /**
     * The songs of [items] marked with the download status the car shows next to a row
     * ({@link MediaConstants#EXTRAS_KEY_DOWNLOAD_STATUS}): downloaded when their id is in [downloaded].
     * Only the song rows are marked; the other rows, and a list with no songs, come back as they are.
     */
    public static List<MediaItem> withDownloadStatus(List<MediaItem> items, Set<String> downloaded) {
        List<MediaItem> marked = new ArrayList<>(items.size());
        boolean changed = false;
        for (MediaItem item : items) {
            if (!isSongRow(item)) {
                marked.add(item);
                continue;
            }
            Bundle extras = item.mediaMetadata.extras == null ? new Bundle() : new Bundle(item.mediaMetadata.extras);
            extras.putLong(MediaConstants.EXTRAS_KEY_DOWNLOAD_STATUS,
                    downloaded.contains(item.mediaId)
                            ? MediaConstants.EXTRAS_VALUE_STATUS_DOWNLOADED
                            : MediaConstants.EXTRAS_VALUE_STATUS_NOT_DOWNLOADED);
            marked.add(item.buildUpon().setMediaMetadata(item.mediaMetadata.buildUpon().setExtras(extras).build()).build());
            changed = true;
        }
        return changed ? marked : items;
    }

    /** A song of the library (not a radio station, a podcast episode or a folder row). */
    public static boolean isSongRow(MediaItem item) {
        Bundle extras = item.mediaMetadata.extras;
        return Boolean.TRUE.equals(item.mediaMetadata.isPlayable)
                && extras != null
                && extras.getString("id") != null
                && Constants.MEDIA_TYPE_MUSIC.equals(extras.getString("type"));
    }

    /**
     * The capabilities, opened on first use so that building the repository needs no profile store.
     * Null when the store cannot be opened: then every operation is sent and none is recorded.
     */
    @Nullable
    private synchronized Capabilities capabilities() {
        if (capabilities == null) {
            try {
                capabilities = new Capabilities();
            } catch (RuntimeException e) {
                return null;
            }
        }
        return capabilities;
    }

    /** The radio capabilities of the active server; null when the profile store cannot be opened (the list is then asked). */
    @Nullable
    private synchronized OperationCapabilities radioCapabilities() {
        if (radioCapabilities == null) {
            try {
                radioCapabilities = RadioCapabilities.forActiveServer();
            } catch (RuntimeException e) {
                return null;
            }
        }
        return radioCapabilities;
    }

    /** False when the active server is recorded as not supporting [operation] (EXT-003, EXT-004). */
    private boolean shouldCall(String operation) {
        Capabilities c = capabilities();
        return c == null || c.shouldCall(operation);
    }

    /** Hands the server's answer to the capability records (only "not supported" is kept) and returns its outcome. */
    private ApiOutcome record(String operation, Response<ApiResponse> response) {
        ApiOutcome outcome = ApiOutcomeClassifier.Companion.getDEFAULT().classify(response);
        Capabilities c = capabilities();
        if (c != null) {
            c.record(operation, outcome);
        }
        return outcome;
    }

    /**
     * The artwork of a row, or null when the server sent no cover id: a row without a cover shows
     * none instead of asking the server for the cover "null" (F-16).
     */
    @Nullable
    static Uri coverArtUriOrNull(@Nullable String coverArtId) {
        return (coverArtId != null && !coverArtId.isEmpty())
                ? AlbumArtContentProvider.contentUri(coverArtId)
                : null;
    }

    private Bundle createContentStyleExtras(boolean gridView) {
        Bundle extras = new Bundle();
        int contentStyle = gridView
                ? MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_GRID_ITEM
                : MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_LIST_ITEM;
        extras.putInt(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_BROWSABLE, contentStyle);
        extras.putInt(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_PLAYABLE, contentStyle);
        return extras;
    }

    private MediaItem createArtist(String artistName, String id, boolean isGridView, String artistCoverArtId){
        return createArtist(artistName, id, isGridView, artistCoverArtId, null);
    }

    private MediaItem createArtist(String artistName, String id, boolean isGridView, String artistCoverArtId, String groupTitle){
        Uri artworkUri = (artistCoverArtId != null && !artistCoverArtId.isEmpty())
                ? AlbumArtContentProvider.contentUri(artistCoverArtId)
                : Uri.parse("android.resource://" + BuildConfig.APPLICATION_ID + "/" + R.drawable.ic_aa_artists);

        Bundle extras = createContentStyleExtras(isGridView);
        if (groupTitle != null) {
            extras.putString(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_GROUP_TITLE, groupTitle);
        }

        MediaMetadata mediaMetadata = new MediaMetadata.Builder()
                .setTitle(artistName)
                .setIsBrowsable(true)
                .setIsPlayable(false)
                .setMediaType(MediaMetadata.MEDIA_TYPE_ARTIST)
                .setArtworkUri(artworkUri)
                .setExtras(extras)
                .build();

        return new MediaItem.Builder()
                .setMediaId(id)
                .setMediaMetadata(mediaMetadata)
                .setUri("")
                .build();
    }

    private MediaItem createAlbum(String albumName, String artirstName, String genre, String id, boolean isPlayable, String albumCoverArtId){
        return createAlbum(albumName, artirstName, genre, id, isPlayable, albumCoverArtId, null);
    }

    private MediaItem createAlbum(String albumName, String artirstName, String genre, String id, boolean isPlayable, String albumCoverArtId, String groupTitle){
        Uri artworkUri = (albumCoverArtId != null && !albumCoverArtId.isEmpty())
                ? AlbumArtContentProvider.contentUri(albumCoverArtId)
                : Uri.parse("android.resource://" + BuildConfig.APPLICATION_ID + "/" + R.drawable.ic_aa_albums);

        MediaMetadata.Builder builder = new MediaMetadata.Builder()
                .setTitle(albumName)
                .setAlbumTitle(albumName)
                .setArtist(artirstName)
                .setGenre(genre)
                .setIsBrowsable(!isPlayable)
                .setIsPlayable(isPlayable)
                .setMediaType(MediaMetadata.MEDIA_TYPE_ALBUM)
                .setArtworkUri(artworkUri);
        if (groupTitle != null) {
            Bundle extras = new Bundle();
            extras.putString(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_GROUP_TITLE, groupTitle);
            builder.setExtras(extras);
        }
        MediaMetadata mediaMetadata = builder.build();

        return new MediaItem.Builder()
                .setMediaId(id)
                .setMediaMetadata(mediaMetadata)
                .setUri("")
                .build();
    }

    /**
     * What marks a song row of a folder as a song of the library, so the car can show whether it is on the
     * phone: its id and its kind, as the rest of the app tells the kinds apart (a podcast episode is a
     * podcast, anything else is music), except that a video is not music. No parent: a tap on the row
     * builds its queue as it did without these extras.
     */
    private static Bundle folderSongExtras(Child child) {
        String type = child.getType();
        String mediaType;
        if (Constants.MEDIA_TYPE_PODCAST.equals(type) || "podcastepisode".equals(type)) {
            mediaType = Constants.MEDIA_TYPE_PODCAST;
        } else if (child.isVideo() || "video".equals(type)) {
            mediaType = "video";
        } else {
            mediaType = Constants.MEDIA_TYPE_MUSIC;
        }
        Bundle extras = new Bundle();
        extras.putString("id", child.getId());
        extras.putString("type", mediaType);
        return extras;
    }

    private static SubsonicResponse getSubsonicResponseOrNull(Response<ApiResponse> response) {
        try {
            return response.body() != null ? response.body().getSubsonicResponse() : null;
        } catch (RuntimeException e) {
            // subsonicResponse is a lateinit property: a body without "subsonic-response" throws on access instead of returning null
            return null;
        }
    }

    public ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> getAlbums(String prefix, String type, int size) {
        // The two alphabetical lists are the catalogue the phone saves; the Home lists are saved as they were
        if ("alphabeticalByName".equals(type) || "alphabeticalByArtist".equals(type)) {
            return savedOrServer(() -> savedAlbumItems(prefix, type, size), () -> getAlbumsFromServer(prefix, type, size));
        }
        if ("recent".equals(type) || "frequent".equals(type) || "newest".equals(type)) {
            return savedOrServer(() -> savedAlbumListItems(prefix, type, size), () -> getAlbumsFromServer(prefix, type, size));
        }
        return getAlbumsFromServer(prefix, type, size);
    }

    /** The saved Home list [type] ("recent", "frequent" or "newest") in the order it was saved, like the server's answer. */
    private List<MediaItem> savedAlbumListItems(String prefix, String type, int size) {
        String server = savedServer();
        if (server == null) return new ArrayList<>();
        List<AlbumID3> albums = savedLibrary.albumList(server, type);
        List<MediaItem> items = new ArrayList<>();
        for (AlbumID3 album : albums.subList(0, Math.min(Math.min(size, ConstantsAA.MAX_ITEMS), albums.size()))) {
            items.add(createAlbum(album.getName(), album.getArtist(), album.getGenre(), prefix + album.getId(), false, album.getCoverArtId(), null));
        }
        return items;
    }

    private ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> getAlbumsFromServer(String prefix, String type, int size) {
        final SettableFuture<LibraryResult<ImmutableList<MediaItem>>> listenableFuture = SettableFuture.create();
        if (size > ConstantsAA.MAX_ITEMS) size = ConstantsAA.MAX_ITEMS;
        final int maxSize = size;

        App.getSubsonicClientInstance(false)
                .getAlbumSongListClient()
                .getAlbumList2(type, maxSize, 0, null, null)
                .enqueue(new Callback<ApiResponse>() {
                    @Override
                    public void onResponse(@NonNull Call<ApiResponse> call, @NonNull Response<ApiResponse> response) {
                        if (response.isSuccessful() && response.body() != null && response.body().getSubsonicResponse().getAlbumList2() != null && response.body().getSubsonicResponse().getAlbumList2().getAlbums() != null) {
                            List<AlbumID3> albums = response.body().getSubsonicResponse().getAlbumList2().getAlbums();

                            // Hack for artist view
                            if("alphabeticalByArtist".equals(type))for(AlbumID3 album : albums){
                                String artistName = album.getArtist();
                                String albumName = album.getName();
                                album.setName(artistName);
                                album.setArtist(albumName);
                            }

                            // Long alphabetical lists get a letter header; the title is the artist in the by-artist view
                            // (after the swap above, so the album's sort name no longer applies there)
                            boolean byName = "alphabeticalByName".equals(type);
                            boolean byArtist = "alphabeticalByArtist".equals(type);

                            List<MediaItem> mediaItems = new ArrayList<>();

                            for (AlbumID3 album : albums) {
                                MediaItem mediaItem = createAlbum(
                                        album.getName(),
                                        album.getArtist(),
                                        album.getGenre(),
                                        prefix + album.getId(),
                                        false,
                                        album.getCoverArtId(),
                                        byName ? CarGroupTitle.ofSortable(album.getName(), album.getSortName())
                                                : byArtist ? CarGroupTitle.ofSortable(album.getName(), null)
                                                : null
                                );
                                mediaItems.add(mediaItem);
                            }

                            LibraryResult<ImmutableList<MediaItem>> libraryResult = LibraryResult.ofItemList(ImmutableList.copyOf(mediaItems), null);

                            listenableFuture.set(libraryResult);
                        } else {
                            listenableFuture.set(ResponseClassifier.emptyOrError(response));
                        }
                    }

                    @Override
                    public void onFailure(@NonNull Call<ApiResponse> call, @NonNull Throwable t) {
                        listenableFuture.setException(t);
                    }
                });

        return listenableFuture;
    }

    public ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> getArtists(String prefix) {
        return savedOrServer(() -> savedArtistItems(prefix), () -> getArtistsFromServer(prefix));
    }

    private ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> getArtistsFromServer(String prefix) {
        final SettableFuture<LibraryResult<ImmutableList<MediaItem>>> listenableFuture = SettableFuture.create();

        App.getSubsonicClientInstance(false)
                .getBrowsingClient()
                .getArtists()
                .enqueue(new Callback<ApiResponse>() {
                    @Override
                    public void onResponse(@NonNull Call<ApiResponse> call, @NonNull Response<ApiResponse> response) {
                        if (response.isSuccessful() && response.body() != null
                                && response.body().getSubsonicResponse().getArtists() != null
                                && response.body().getSubsonicResponse().getArtists().getIndices() != null) {

                            List<IndexID3> indices = response.body().getSubsonicResponse().getArtists().getIndices();
                            List<MediaItem> mediaItems = new ArrayList<>();

                            int count = 0;
                            for (IndexID3 index : indices) {
                                if (index.getArtists() != null && count < ConstantsAA.MAX_ITEMS) {
                                    // the server's index name is already the letter of the group
                                    String groupTitle = (index.getName() == null || index.getName().trim().isEmpty())
                                            ? CarGroupTitle.OTHER
                                            : index.getName().trim();
                                    for (ArtistID3 artist : index.getArtists()) {
                                        if (count >= ConstantsAA.MAX_ITEMS) break;

                                        MediaItem mediaItem = createArtist(
                                                artist.getName(),
                                                prefix + artist.getId(),
                                                Preferences.isAndroidAutoAlbumViewEnabled(),
                                                artist.getCoverArtId(),
                                                groupTitle
                                        );

                                        mediaItems.add(mediaItem);
                                        count++;
                                    }
                                }
                            }

                            LibraryResult<ImmutableList<MediaItem>> libraryResult = LibraryResult.ofItemList(ImmutableList.copyOf(mediaItems), null);

                            listenableFuture.set(libraryResult);
                        } else {
                            listenableFuture.set(ResponseClassifier.emptyOrError(response));
                        }
                    }

                    @Override
                    public void onFailure(@NonNull Call<ApiResponse> call, @NonNull Throwable t) {
                        listenableFuture.setException(t);
                    }
                });
        return listenableFuture;
    }

    public ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> getStarredSongs() {
        return savedOrServer(this::savedStarredSongItems, this::getStarredSongsFromServer);
    }

    private ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> getStarredSongsFromServer() {
        final SettableFuture<LibraryResult<ImmutableList<MediaItem>>> listenableFuture = SettableFuture.create();

        App.getSubsonicClientInstance(false)
                .getAlbumSongListClient()
                .getStarred2()
                .enqueue(new Callback<ApiResponse>() {
                    @Override
                    public void onResponse(@NonNull Call<ApiResponse> call, @NonNull Response<ApiResponse> response) {
                        if (response.isSuccessful() && response.body() != null && response.body().getSubsonicResponse().getStarred2() != null && response.body().getSubsonicResponse().getStarred2().getSongs() != null) {
                            List<Child> songs = response.body().getSubsonicResponse().getStarred2().getSongs();

                            setChildrenMetadata(songs);

                            if( !Preferences.isAndroidAutoShuffleStarredTracksEnabled() ) {
                                songs = songs.subList(0, Math.min(ConstantsAA.MAX_ITEMS, songs.size()));
                            }
                            else {
                                MusicUtil.ratingFilter(songs);
                                Collections.shuffle(songs);
                                songs = songs.subList(0, Math.min(ConstantsAA.MAX_SHUFFLE_ITEMS, songs.size()));
                            }

                            List<MediaItem> mediaItems = MappingUtil.mapMediaItems(songs, ConstantsAA.QUEUE_CACHED_SOURCE);

                            LibraryResult<ImmutableList<MediaItem>> libraryResult = LibraryResult.ofItemList(ImmutableList.copyOf(mediaItems), null);

                            listenableFuture.set(libraryResult);
                        } else {
                            listenableFuture.set(ResponseClassifier.emptyOrError(response));
                        }
                    }

                    @Override
                    public void onFailure(@NonNull Call<ApiResponse> call, @NonNull Throwable t) {
                        listenableFuture.setException(t);
                    }
                });

        return listenableFuture;
    }

    public ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> getRandomSongs(int count) {
        final SettableFuture<LibraryResult<ImmutableList<MediaItem>>> listenableFuture = SettableFuture.create();

        App.getSubsonicClientInstance(false)
                .getAlbumSongListClient()
                .getRandomSongs(count, null, null)
                .enqueue(new Callback<ApiResponse>() {
                    @Override
                    public void onResponse(@NonNull Call<ApiResponse> call, @NonNull Response<ApiResponse> response) {
                        if (response.isSuccessful() && response.body() != null && response.body().getSubsonicResponse().getRandomSongs() != null && response.body().getSubsonicResponse().getRandomSongs().getSongs() != null) {
                            List<Child> songs = response.body().getSubsonicResponse().getRandomSongs().getSongs();

                            // Random songs are a shuffle: the minimum star rating setting applies.
                            MusicUtil.ratingFilter(songs);
                            setChildrenMetadata(songs);

                            List<MediaItem> mediaItems = MappingUtil.mapMediaItems(songs, ConstantsAA.QUEUE_CACHED_SOURCE);

                            LibraryResult<ImmutableList<MediaItem>> libraryResult = LibraryResult.ofItemList(ImmutableList.copyOf(mediaItems), null);

                            listenableFuture.set(libraryResult);
                        } else {
                            listenableFuture.set(ResponseClassifier.emptyOrError(response));
                        }
                    }

                    @Override
                    public void onFailure(@NonNull Call<ApiResponse> call, @NonNull Throwable t) {
                        listenableFuture.setException(t);
                    }
                });

        return listenableFuture;
    }

    public ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> getRecentlyPlayedSongs(String server, int count) {
        final SettableFuture<LibraryResult<ImmutableList<MediaItem>>> listenableFuture = SettableFuture.create();

        // One read on a thread, like getDownloadedSongs: an observer would stay attached for the life
        // of the process (Room returns a new LiveData on every call) and re-run on every insert.
        new Thread(() -> {
            // Any throw here must resolve the future, otherwise the Android Auto
            // browse request hangs forever with no error feedback.
            try {
                List<Chronology> chronology = chronologyDao.getLastPlayedSync(server, count);

                if (chronology != null && !chronology.isEmpty()) {
                    List<Child> songs = new ArrayList<>(chronology);

                    setChildrenMetadata(songs);

                    List<MediaItem> mediaItems = MappingUtil.mapMediaItems(songs, ConstantsAA.QUEUE_CACHED_SOURCE);

                    LibraryResult<ImmutableList<MediaItem>> libraryResult = LibraryResult.ofItemList(ImmutableList.copyOf(mediaItems), null);

                    listenableFuture.set(libraryResult);
                } else {
                    // no history yet is an empty list, not an error
                    listenableFuture.set(LibraryResult.ofItemList(ImmutableList.of(), null));
                }
            } catch (Exception e) {
                listenableFuture.setException(e);
            }
        }).start();

        return listenableFuture;
    }

    public ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> getDownloadedSongs() {
        final SettableFuture<LibraryResult<ImmutableList<MediaItem>>> listenableFuture = SettableFuture.create();

        new Thread(() -> {
            // Any throw here must resolve the future, otherwise the Android Auto
            // browse request hangs forever with no error feedback.
            try {
                // The active server's downloads only; the list is empty while no server is active.
                List<Download> downloads = new DownloadRepository().getAllDownloads();

                if (downloads != null && !downloads.isEmpty()) {
                    if( !Preferences.isAndroidAutoShuffleDownloadedTracksEnabled() ) {
                        downloads = downloads.subList(0, Math.min(ConstantsAA.MAX_ITEMS, downloads.size()));
                    }
                    else {
                        // A shuffled list is a mix: the minimum star rating setting applies.
                        downloads = new ArrayList<>(downloads);
                        downloads.removeIf(download -> !MusicUtil.isRatingAccepted(download));
                        Collections.shuffle(downloads);
                        downloads = downloads.subList(0, Math.min(ConstantsAA.MAX_SHUFFLE_ITEMS, downloads.size()));
                    }

                    List<Child> songs = new ArrayList<>(downloads);

                    setChildrenMetadata(songs);

                    List<MediaItem> mediaItems = MappingUtil.mapMediaItems(songs, ConstantsAA.QUEUE_CACHED_SOURCE);

                    listenableFuture.set(LibraryResult.ofItemList(ImmutableList.copyOf(mediaItems), null));
                } else {
                    listenableFuture.set(LibraryResult.ofItemList(ImmutableList.of(), null));
                }
            } catch (Exception e) {
                listenableFuture.setException(e);
            }
        }).start();

        return listenableFuture;
    }

    public ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> getStarredAlbums(String prefix) {
        return savedOrServer(() -> savedStarredAlbumItems(prefix), () -> getStarredAlbumsFromServer(prefix));
    }

    private ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> getStarredAlbumsFromServer(String prefix) {

        final SettableFuture<LibraryResult<ImmutableList<MediaItem>>> listenableFuture = SettableFuture.create();

        App.getSubsonicClientInstance(false)
                .getAlbumSongListClient()
                .getStarred2()
                .enqueue(new Callback<ApiResponse>() {
                    @Override
                    public void onResponse(@NonNull Call<ApiResponse> call, @NonNull Response<ApiResponse> response) {
                        if (response.isSuccessful() && response.body() != null && response.body().getSubsonicResponse().getStarred2() != null && response.body().getSubsonicResponse().getStarred2().getAlbums() != null) {
                            List<AlbumID3> albums = response.body().getSubsonicResponse().getStarred2().getAlbums();
                            albums = albums.subList(0, Math.min(ConstantsAA.MAX_ITEMS, albums.size()));

                            List<MediaItem> mediaItems = new ArrayList<>();

                            for (AlbumID3 album : albums) {
                                MediaItem mediaItem = createAlbum(
                                        album.getName(),
                                        album.getArtist(),
                                        album.getGenre(),
                                        prefix + album.getId(),
                                        false,
                                        album.getCoverArtId()
                                );
                                mediaItems.add(mediaItem);
                            }

                            LibraryResult<ImmutableList<MediaItem>> libraryResult = LibraryResult.ofItemList(ImmutableList.copyOf(mediaItems), null);

                            listenableFuture.set(libraryResult);
                        } else {
                            listenableFuture.set(ResponseClassifier.emptyOrError(response));
                        }
                    }

                    @Override
                    public void onFailure(@NonNull Call<ApiResponse> call, @NonNull Throwable t) {

                    }
                });

        return listenableFuture;
    }

    public ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> getStarredArtists(String prefix) {
        return savedOrServer(() -> savedStarredArtistItems(prefix), () -> getStarredArtistsFromServer(prefix));
    }

    private ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> getStarredArtistsFromServer(String prefix) {
        final SettableFuture<LibraryResult<ImmutableList<MediaItem>>> listenableFuture = SettableFuture.create();

        App.getSubsonicClientInstance(false)
                .getAlbumSongListClient()
                .getStarred2()
                .enqueue(new Callback<ApiResponse>() {
                    @Override
                    public void onResponse(@NonNull Call<ApiResponse> call, @NonNull Response<ApiResponse> response) {
                        if (response.isSuccessful() && response.body() != null && response.body().getSubsonicResponse().getStarred2() != null && response.body().getSubsonicResponse().getStarred2().getArtists() != null) {
                            List<ArtistID3> artists = response.body().getSubsonicResponse().getStarred2().getArtists();
                            artists = artists.subList(0, Math.min(ConstantsAA.MAX_ITEMS, artists.size()));

                            artists.sort((a1, a2) -> {
                                String name1 = a1.getName() != null ? a1.getName() : "";
                                String name2 = a2.getName() != null ? a2.getName() : "";
                                return name1.compareToIgnoreCase(name2);
                            });

                            List<MediaItem> mediaItems = new ArrayList<>();

                            for (ArtistID3 artist : artists) {
                                MediaItem mediaItem = createArtist(
                                        artist.getName(),
                                        prefix + artist.getId(),
                                        Preferences.isAndroidAutoAlbumViewEnabled(),
                                        artist.getCoverArtId()
                                );
                                mediaItems.add(mediaItem);
                            }
                            LibraryResult<ImmutableList<MediaItem>> libraryResult = LibraryResult.ofItemList(ImmutableList.copyOf(mediaItems), null);

                            listenableFuture.set(libraryResult);
                        } else {
                            listenableFuture.set(ResponseClassifier.emptyOrError(response));
                        }
                    }

                    @Override
                    public void onFailure(@NonNull Call<ApiResponse> call, @NonNull Throwable t) {
                        listenableFuture.setException(t);
                    }
                });

        return listenableFuture;
    }

    public ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> getMusicFolders(String prefix) {
        final SettableFuture<LibraryResult<ImmutableList<MediaItem>>> listenableFuture = SettableFuture.create();

        App.getSubsonicClientInstance(false)
                .getBrowsingClient()
                .getMusicFolders()
                .enqueue(new Callback<ApiResponse>() {
                    @Override
                    public void onResponse(@NonNull Call<ApiResponse> call, @NonNull Response<ApiResponse> response) {
                        if (response.isSuccessful() && response.body() != null && response.body().getSubsonicResponse().getMusicFolders() != null && response.body().getSubsonicResponse().getMusicFolders().getMusicFolders() != null) {
                            List<MusicFolder> musicFolders = response.body().getSubsonicResponse().getMusicFolders().getMusicFolders();

                            List<MediaItem> mediaItems = new ArrayList<>();
                            Uri artworkUri = Uri.parse("android.resource://" + BuildConfig.APPLICATION_ID + "/" + R.drawable.ic_aa_folders);

                            for (MusicFolder musicFolder : musicFolders) {
                                MediaMetadata mediaMetadata = new MediaMetadata.Builder()
                                        .setTitle(musicFolder.getName())
                                        .setIsBrowsable(true)
                                        .setIsPlayable(false)
                                        .setMediaType(MediaMetadata.MEDIA_TYPE_FOLDER_MIXED)
                                        .setArtworkUri(artworkUri)
                                        .build();

                                MediaItem mediaItem = new MediaItem.Builder()
                                        .setMediaId(prefix + musicFolder.getId())
                                        .setMediaMetadata(mediaMetadata)
                                        .setUri("")
                                        .build();

                                mediaItems.add(mediaItem);
                            }

                            LibraryResult<ImmutableList<MediaItem>> libraryResult = LibraryResult.ofItemList(ImmutableList.copyOf(mediaItems), null);

                            listenableFuture.set(libraryResult);
                        } else {
                            listenableFuture.set(ResponseClassifier.emptyOrError(response));
                        }
                    }

                    @Override
                    public void onFailure(@NonNull Call<ApiResponse> call, @NonNull Throwable t) {
                        listenableFuture.setException(t);
                    }
                });

        return listenableFuture;
    }

    public ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> getIndexes(String prefix, String id) {
        final SettableFuture<LibraryResult<ImmutableList<MediaItem>>> listenableFuture = SettableFuture.create();

        App.getSubsonicClientInstance(false)
                .getBrowsingClient()
                .getIndexes(id, null)
                .enqueue(new Callback<ApiResponse>() {
                    @Override
                    public void onResponse(@NonNull Call<ApiResponse> call, @NonNull Response<ApiResponse> response) {
                        SubsonicResponse subsonicResponse = getSubsonicResponseOrNull(response);
                        if (response.isSuccessful() && subsonicResponse != null && subsonicResponse.getIndexes() != null) {
                            List<MediaItem> mediaItems = new ArrayList<>();

                            if (response.body().getSubsonicResponse().getIndexes().getIndices() != null) {
                                List<Index> indices = response.body().getSubsonicResponse().getIndexes().getIndices();

                                for (Index index : indices) {
                                    if (index.getArtists() != null) {
                                        for (Artist artist : index.getArtists()) {
                                            MediaMetadata mediaMetadata = new MediaMetadata.Builder()
                                                    .setTitle(artist.getName())
                                                    .setIsBrowsable(true)
                                                    .setIsPlayable(false)
                                                    .setMediaType(MediaMetadata.MEDIA_TYPE_ARTIST)
                                                    .build();

                                            MediaItem mediaItem = new MediaItem.Builder()
                                                    .setMediaId(prefix + artist.getId())
                                                    .setMediaMetadata(mediaMetadata)
                                                    .setUri("")
                                                    .build();

                                            mediaItems.add(mediaItem);
                                        }
                                    }
                                }
                            }

                            if (response.body().getSubsonicResponse().getIndexes().getChildren() != null) {
                                List<Child> children = response.body().getSubsonicResponse().getIndexes().getChildren();

                                for (Child song : children) {
                                    Uri artworkUri = coverArtUriOrNull(song.getCoverArtId());

                                    MediaMetadata mediaMetadata = new MediaMetadata.Builder()
                                            .setTitle(song.getTitle())
                                            .setAlbumTitle(song.getAlbum())
                                            .setArtist(song.getArtist())
                                            .setIsBrowsable(false)
                                            .setIsPlayable(true)
                                            .setMediaType(MediaMetadata.MEDIA_TYPE_MUSIC)
                                            .setArtworkUri(artworkUri)
                                            .setExtras(folderSongExtras(song))
                                            .build();

                                    MediaItem mediaItem = new MediaItem.Builder()
                                            .setMediaId(song.getId())
                                            .setMediaMetadata(mediaMetadata)
                                            .setUri(MusicUtil.getStreamUri(song.getId()))
                                            .build();

                                    mediaItems.add(mediaItem);
                                }

                                setChildrenMetadata(children);
                            }

                            LibraryResult<ImmutableList<MediaItem>> libraryResult = LibraryResult.ofItemList(ImmutableList.copyOf(mediaItems), null);

                            listenableFuture.set(libraryResult);
                        } else {
                            listenableFuture.set(ResponseClassifier.emptyOrError(response));
                        }
                    }

                    @Override
                    public void onFailure(@NonNull Call<ApiResponse> call, @NonNull Throwable t) {
                        listenableFuture.setException(t);
                    }
                });

        return listenableFuture;
    }

    public ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> getDirectories(String prefix, String id) {
        final SettableFuture<LibraryResult<ImmutableList<MediaItem>>> listenableFuture = SettableFuture.create();

        App.getSubsonicClientInstance(false)
                .getBrowsingClient()
                .getMusicDirectory(id)
                .enqueue(new Callback<ApiResponse>() {
                    @Override
                    public void onResponse(@NonNull Call<ApiResponse> call, @NonNull Response<ApiResponse> response) {
                        SubsonicResponse subsonicResponse = getSubsonicResponseOrNull(response);
                        if (response.isSuccessful() && subsonicResponse != null && subsonicResponse.getDirectory() != null && subsonicResponse.getDirectory().getChildren() != null) {
                            Directory directory = response.body().getSubsonicResponse().getDirectory();

                            List<MediaItem> mediaItems = new ArrayList<>();

                            for (Child child : directory.getChildren()) {
                                Uri artworkUri = coverArtUriOrNull(child.getCoverArtId());

                                MediaMetadata mediaMetadata = new MediaMetadata.Builder()
                                        .setTitle(child.getTitle())
                                        .setIsBrowsable(child.isDir())
                                        .setIsPlayable(!child.isDir())
                                        .setMediaType(MediaMetadata.MEDIA_TYPE_FOLDER_MIXED)
                                        .setArtworkUri(artworkUri)
                                        .setExtras(child.isDir() ? null : folderSongExtras(child))
                                        .build();

                                MediaItem mediaItem = new MediaItem.Builder()
                                        .setMediaId(child.isDir() ? prefix + child.getId() : child.getId())
                                        .setMediaMetadata(mediaMetadata)
                                        .setUri(!child.isDir() ? MusicUtil.getStreamUri(child.getId()) : Uri.parse(""))
                                        .build();

                                mediaItems.add(mediaItem);
                            }

                            setChildrenMetadata(directory.getChildren().stream().filter(child -> !child.isDir()).collect(Collectors.toList()));

                            LibraryResult<ImmutableList<MediaItem>> libraryResult = LibraryResult.ofItemList(ImmutableList.copyOf(mediaItems), null);

                            listenableFuture.set(libraryResult);
                        } else {
                            listenableFuture.set(ResponseClassifier.emptyOrError(response));
                        }
                    }

                    @Override
                    public void onFailure(@NonNull Call<ApiResponse> call, @NonNull Throwable t) {
                        listenableFuture.setException(t);
                    }
                });

        return listenableFuture;
    }

    public ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> getPlaylists(String prefix) {
        return savedOrServer(() -> savedPlaylistItems(prefix), () -> getPlaylistsFromServer(prefix));
    }

    private ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> getPlaylistsFromServer(String prefix) {
        final SettableFuture<LibraryResult<ImmutableList<MediaItem>>> listenableFuture = SettableFuture.create();

        App.getSubsonicClientInstance(false)
                .getPlaylistClient()
                .getPlaylists()
                .enqueue(new Callback<ApiResponse>() {
                    @Override
                    public void onResponse(@NonNull Call<ApiResponse> call, @NonNull Response<ApiResponse> response) {
                        if (response.isSuccessful() && response.body() != null && response.body().getSubsonicResponse().getPlaylists() != null && response.body().getSubsonicResponse().getPlaylists().getPlaylists() != null) {
                            List<Playlist> playlists = response.body().getSubsonicResponse().getPlaylists().getPlaylists();
                            playlists = playlists.subList(0, Math.min(ConstantsAA.MAX_ITEMS, playlists.size()));

                            List<MediaItem> mediaItems = new ArrayList<>();

                            for (Playlist playlist : playlists) {
                                String coverId = playlist.getCoverArtId();
                                Uri artworkUri = (coverId != null && !coverId.isEmpty())
                                        ? AlbumArtContentProvider.contentUri(coverId)
                                        : Uri.parse("android.resource://" + BuildConfig.APPLICATION_ID + "/" + R.drawable.ic_aa_playlist);

                                MediaMetadata mediaMetadata = new MediaMetadata.Builder()
                                        .setTitle(playlist.getName())
                                        .setIsBrowsable(true)
                                        .setIsPlayable(false)
                                        .setMediaType(MediaMetadata.MEDIA_TYPE_PLAYLIST)
                                        .setArtworkUri(artworkUri)
                                        .build();

                                MediaItem mediaItem = new MediaItem.Builder()
                                        .setMediaId(prefix + playlist.getId())
                                        .setMediaMetadata(mediaMetadata)
                                        .setUri("")
                                        .build();

                                mediaItems.add(mediaItem);
                            }

                            LibraryResult<ImmutableList<MediaItem>> libraryResult = LibraryResult.ofItemList(ImmutableList.copyOf(mediaItems), null);

                            listenableFuture.set(libraryResult);
                        } else {
                            listenableFuture.set(ResponseClassifier.emptyOrError(response));
                        }
                    }

                    @Override
                    public void onFailure(@NonNull Call<ApiResponse> call, @NonNull Throwable t) {
                        listenableFuture.setException(t);
                    }
                });

        return listenableFuture;
    }

    /**
     * The car's Podcast node: the server's newest episodes online; the episodes downloaded to the phone while the
     * server cannot be asked or when the request fails. The car cannot dim rows as the phone does, so the episodes
     * that are not on the phone are left out rather than listed and unplayable.
     */
    public ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> getNewestPodcastEpisodes(int count) {
        // A server that said "not supported" is not asked again: the node is empty, as the phone's list is
        // (no request, and never an error screen). The node itself stays in the tree.
        if (!shouldCall(OP_GET_NEWEST_PODCASTS)) {
            final SettableFuture<LibraryResult<ImmutableList<MediaItem>>> empty = SettableFuture.create();
            empty.set(LibraryResult.ofItemList(ImmutableList.of(), null));
            return empty;
        }

        return savedOrServer(() -> savedPodcastEpisodeItems(count), () -> getNewestPodcastEpisodesFromServer(count));
    }

    private List<MediaItem> savedPodcastEpisodeItems(int count) {
        String server = savedServer();
        if (server == null) return new ArrayList<>();
        List<Child> episodes = new ArrayList<>(savedLibrary.podcastEpisodes(server));
        episodes = new ArrayList<>(episodes.subList(0, Math.min(count, episodes.size())));
        setChildrenMetadata(episodes);
        return MappingUtil.mapMediaItems(episodes, ConstantsAA.QUEUE_CACHED_SOURCE);
    }

    private ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> getNewestPodcastEpisodesFromServer(int count) {
        final SettableFuture<LibraryResult<ImmutableList<MediaItem>>> listenableFuture = SettableFuture.create();

        App.getSubsonicClientInstance(false)
                .getPodcastClient()
                .getNewestPodcasts(count)
                .enqueue(new Callback<ApiResponse>() {
                    @Override
                    public void onResponse(@NonNull Call<ApiResponse> call, @NonNull Response<ApiResponse> response) {
                        ApiOutcome outcome = record(OP_GET_NEWEST_PODCASTS, response);
                        SubsonicResponse subsonicResponse = getSubsonicResponseOrNull(response);
                        if (ApiOutcome.NotSupported.INSTANCE.equals(outcome)) {
                            // The same empty node the next calls give without a request.
                            listenableFuture.set(LibraryResult.ofItemList(ImmutableList.of(), null));
                        } else if (response.isSuccessful() && subsonicResponse != null && subsonicResponse.getNewestPodcasts() != null && subsonicResponse.getNewestPodcasts().getEpisodes() != null) {
                            List<PodcastEpisode> episodes = subsonicResponse.getNewestPodcasts().getEpisodes();

                            List<MediaItem> mediaItems = new ArrayList<>();

                            for (PodcastEpisode episode : episodes) {
                                Uri artworkUri = coverArtUriOrNull(episode.getCoverArtId());

                                MediaMetadata mediaMetadata = new MediaMetadata.Builder()
                                        .setTitle(episode.getTitle())
                                        .setIsBrowsable(false)
                                        .setIsPlayable(true)
                                        .setMediaType(MediaMetadata.MEDIA_TYPE_PODCAST_EPISODE)
                                        .setArtworkUri(artworkUri)
                                        .build();

                                MediaItem mediaItem = new MediaItem.Builder()
                                        .setMediaId(episode.getId())
                                        .setMediaMetadata(mediaMetadata)
                                        .setUri(MusicUtil.getStreamUri(episode.getStreamId()))
                                        .build();

                                mediaItems.add(mediaItem);
                            }

                            setPodcastEpisodesMetadata(episodes);

                            LibraryResult<ImmutableList<MediaItem>> libraryResult = LibraryResult.ofItemList(ImmutableList.copyOf(mediaItems), null);

                            listenableFuture.set(libraryResult);
                        } else {
                            listenableFuture.set(ResponseClassifier.emptyOrError(response));
                        }
                    }

                    @Override
                    public void onFailure(@NonNull Call<ApiResponse> call, @NonNull Throwable t) {
                        listenableFuture.setException(t);
                    }
                });

        return listenableFuture;
    }

    /**
     * The radio stations, by the phone's rule: an ok answer lists the server's stations with the ones stored
     * on the device; any other answer, and a server whose API version predates the call, lists what is saved
     * (an empty saved list is an empty list). A refused sign-in is not covered by what is saved: it goes on as
     * the error, and so does a failed answer when nothing is saved ({@link #savedOrServer}).
     */
    public ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> getInternetRadioStations() {
        return savedOrServer(this::savedRadioItems, this::getInternetRadioStationsFromServer);
    }

    /** The phone's saved stations (the server's and the phone-only ones), by name. Recorded so a tapped station resolves. */
    private List<MediaItem> savedRadioItems() {
        // No active server reads the partition the phone uses for it ("" as in RadioRepository): the stations
        // stored on the device need no server.
        String server = savedServer();
        List<InternetRadioStation> stations = savedLibrary.radioStations(server == null ? "" : server);
        List<MediaItem> items = new ArrayList<>();
        for (InternetRadioStation station : stations) {
            items.add(MappingUtil.mapInternetRadioStation(station));
        }
        setInternetRadioStationsMetadata(stations);
        return items;
    }

    private ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> getInternetRadioStationsFromServer() {
        final SettableFuture<LibraryResult<ImmutableList<MediaItem>>> listenableFuture = SettableFuture.create();

        // The list is not asked only where the server's documented API version (or documentation) says it has none:
        // the node lists what is saved, as the phone does. An answer that merely looks like it is never remembered.
        OperationCapabilities radio = radioCapabilities();
        if (radio != null && radio.state(OP_GET_INTERNET_RADIO_STATIONS) == CapabilityState.NOT_SUPPORTED) {
            listenableFuture.setFuture(runSaved(this::savedRadioItems));
            return listenableFuture;
        }

        App.getSubsonicClientInstance(false)
                .getInternetRadioClient()
                .getInternetRadioStations()
                .enqueue(new Callback<ApiResponse>() {
                    @Override
                    public void onResponse(@NonNull Call<ApiResponse> call, @NonNull Response<ApiResponse> response) {
                        // Only an ok answer is remembered, as supported.
                        AnswerEvidence evidence = AnswerEvidenceClassifier.INSTANCE.classify(response);
                        if (radio != null) {
                            radio.record(OP_GET_INTERNET_RADIO_STATIONS, evidence);
                        }

                        SessionError error = ResponseClassifier.classify(response);
                        if (error != null) {
                            // The server did not serve the list (a server error, a missing route, an HTTP 5xx, 408 or 429, a malformed
                            // answer, "not found"): what is saved stands in for it, an empty list when nothing is saved, never an error.
                            if (AnswerEvidenceClassifier.INSTANCE.isServerFailure(evidence)) {
                                listenableFuture.setFuture(runSaved(AutomotiveRepository.this::savedRadioItems));
                                return;
                            }
                            // Not an ok answer. A refused sign-in lists what is saved, as the phone does, and is
                            // the sign-in error only when nothing is saved. Any other failure goes on as the error, and
                            // savedOrServer answers with what is saved, if any.
                            if (error.code == SessionError.ERROR_SESSION_AUTHENTICATION_EXPIRED) {
                                listenableFuture.setFuture(orSaved(
                                        AutomotiveRepository.this::savedRadioItems, LibraryResult.ofError(error), null));
                            } else {
                                listenableFuture.set(LibraryResult.ofError(error));
                            }
                            return;
                        }

                        // An ok answer is the server's whole list: a server with no stations omits the list (an
                        // empty list is an empty node, not an error: F-24), but the user's locally-added radios
                        // must still appear, so the local stations are always merged in below. See #810.
                        final List<InternetRadioStation> serverStations = new ArrayList<>();
                        SubsonicResponse subsonicResponse = getSubsonicResponseOrNull(response);
                        if (subsonicResponse != null && subsonicResponse.getInternetRadioStations() != null && subsonicResponse.getInternetRadioStations().getInternetRadioStations() != null) {
                            serverStations.addAll(subsonicResponse.getInternetRadioStations().getInternetRadioStations());
                        }

                        listLocalAndServerStations(listenableFuture, serverStations);
                    }

                    @Override
                    public void onFailure(@NonNull Call<ApiResponse> call, @NonNull Throwable t) {
                        // A malformed answer (an unreadable body) is a server failure too: saved stations, never an error.
                        boolean serverFailure;
                        try {
                            serverFailure = AnswerEvidenceClassifier.INSTANCE.isServerFailure(AnswerEvidenceClassifier.INSTANCE.classify(t));
                        } catch (RuntimeException | Error e) {
                            serverFailure = false;
                        }
                        if (serverFailure) {
                            listenableFuture.setFuture(runSaved(AutomotiveRepository.this::savedRadioItems));
                        } else {
                            listenableFuture.setException(t);
                        }
                    }
                });

        return listenableFuture;
    }

    // Completes [listenableFuture] with the server's stations merged with the ones stored on the device.
    // The database is read off the calling thread.
    private void listLocalAndServerStations(
            SettableFuture<LibraryResult<ImmutableList<MediaItem>>> listenableFuture,
            List<InternetRadioStation> serverStations) {
        new Thread(() -> {
            List<InternetRadioStation> localStations = new ArrayList<>();
            for (InternetRadioStationCache cache : AppDatabase.getInstance().internetRadioStationDao().getLocal()) {
                localStations.add(cache.toInternetRadioStation());
            }

            List<InternetRadioStation> radioStations = mergeAndSortRadioStations(serverStations, localStations);

            List<MediaItem> mediaItems = new ArrayList<>();
            for (InternetRadioStation radioStation : radioStations) {
                mediaItems.add(MappingUtil.mapInternetRadioStation(radioStation));
            }

            setInternetRadioStationsMetadata(radioStations);

            listenableFuture.set(LibraryResult.ofItemList(ImmutableList.copyOf(mediaItems), null));
        }).start();
    }

    // Merge the server's internet radios with the user's locally-added ones, sorted by name
    // (case-insensitive, null names first). Pulled out so the #810 behavior, locals always
    // included even when the server returns none, is covered by a unit test.
    static List<InternetRadioStation> mergeAndSortRadioStations(
            List<InternetRadioStation> serverStations,
            List<InternetRadioStation> localStations) {
        List<InternetRadioStation> merged = new ArrayList<>();
        if (serverStations != null) merged.addAll(serverStations);
        if (localStations != null) merged.addAll(localStations);
        merged.sort(java.util.Comparator.comparing(
                station -> station.getName() == null ? "" : station.getName(),
                String.CASE_INSENSITIVE_ORDER));
        return merged;
    }

    public ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> getAlbumTracks(String id) {
        return savedOrServer(() -> savedAlbumTrackItems(id), () -> getAlbumTracksFromServer(id));
    }

    private ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> getAlbumTracksFromServer(String id) {
        final SettableFuture<LibraryResult<ImmutableList<MediaItem>>> listenableFuture = SettableFuture.create();

        App.getSubsonicClientInstance(false)
                .getBrowsingClient()
                .getAlbum(id)
                .enqueue(new Callback<ApiResponse>() {
                    @Override
                    public void onResponse(@NonNull Call<ApiResponse> call, @NonNull Response<ApiResponse> response) {
                        if (response.isSuccessful() && response.body() != null && response.body().getSubsonicResponse().getAlbum() != null && response.body().getSubsonicResponse().getAlbum().getSongs() != null) {
                            AlbumWithSongsID3 album = response.body().getSubsonicResponse().getAlbum();
                            List<Child> tracks = album.getSongs();

                            setChildrenMetadata(tracks);

                            List<MediaItem> mediaItems = MappingUtil.mapMediaItems(tracks, ConstantsAA.QUEUE_CACHED_SOURCE);

                            setAlbumTrackSubtitles(tracks, album.getArtist(), mediaItems);
                            setMultiDiscTitleGrouping(AppLocale.INSTANCE.localized(App.getContext()), album.getDiscTitles(), mediaItems);

                            LibraryResult<ImmutableList<MediaItem>> libraryResult = LibraryResult.ofItemList(ImmutableList.copyOf(mediaItems), null);

                            listenableFuture.set(libraryResult);
                        } else {
                            listenableFuture.set(ResponseClassifier.emptyOrError(response));
                        }
                    }

                    @Override
                    public void onFailure(@NonNull Call<ApiResponse> call, @NonNull Throwable t) {
                        listenableFuture.setException(t);
                    }
                });

        return listenableFuture;
    }

    /**
     * The line the car shows under each track of an album: its number and length, and its artist
     * only when that is not the album artist. Only the subtitle is set: the artist, the ids and the
     * extras stay as they are, because these same items are what a tapped track plays and what the
     * Now Playing screen shows.
     */
    static void setAlbumTrackSubtitles(List<Child> tracks, String albumArtist, List<MediaItem> mediaItems) {
        for (int i = 0; i < mediaItems.size() && i < tracks.size(); i++) {
            Child track = tracks.get(i);
            String subtitle = CarTrackSubtitle.of(track.getTrack(), track.getDuration(), track.getArtist(), albumArtist);
            if (subtitle == null) {
                continue;
            }

            MediaItem mediaItem = mediaItems.get(i);
            MediaMetadata metadata = mediaItem.mediaMetadata.buildUpon().setSubtitle(subtitle).build();
            mediaItems.set(i, mediaItem.buildUpon().setMediaMetadata(metadata).build());
        }
    }

    /**
     * Search results with a heading over each kind, in the order artists, albums, songs. Only the
     * group title in the extras is added: the ids (which the voice routing reads by prefix) and the
     * rest of each item stay as they are. A kind with no results has no heading.
     */
    static List<MediaItem> groupSearchResults(Context context, List<MediaItem> artists, List<MediaItem> albums, List<MediaItem> songs) {
        List<MediaItem> grouped = new ArrayList<>();
        addGroup(grouped, artists, context.getString(R.string.search_title_artist));
        addGroup(grouped, albums, context.getString(R.string.search_title_album));
        addGroup(grouped, songs, context.getString(R.string.search_title_song));
        return grouped;
    }

    private static void addGroup(List<MediaItem> into, List<MediaItem> items, String title) {
        for (MediaItem item : items) {
            Bundle extras = item.mediaMetadata.extras == null ? new Bundle() : new Bundle(item.mediaMetadata.extras);
            extras.putString(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_GROUP_TITLE, title);
            into.add(item.buildUpon().setMediaMetadata(item.mediaMetadata.buildUpon().setExtras(extras).build()).build());
        }
    }

    static void setMultiDiscTitleGrouping(Context context, List<DiscTitle> discTitles, List<MediaItem> mediaItems) {
        Map<Integer, String> discTitleMap = getMultiDiscTitles(context, discTitles, mediaItems);

        if (discTitleMap.isEmpty()) {
            return;
        }

        for (int i = 0; i < mediaItems.size(); i++) {
            var mediaItem = mediaItems.get(i);
            var disc = mediaItem.mediaMetadata.discNumber;

            if (disc == null) {
                continue;
            }

            Bundle extras = mediaItem.mediaMetadata.extras == null ? new Bundle() : new Bundle(mediaItem.mediaMetadata.extras);

            extras.putString(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_GROUP_TITLE, discTitleMap.get(disc));

            var metadata = mediaItem.mediaMetadata.buildUpon().setExtras(extras).build();

            mediaItems.set(i, mediaItem.buildUpon().setMediaMetadata(metadata).build());
        }
    }

    static Map<Integer, String> getMultiDiscTitles(Context context, List<DiscTitle> discTitles, List<MediaItem> mediaItems) {
        var discs = mediaItems.stream()
                .map(it -> it.mediaMetadata.discNumber)
                .filter(Objects::nonNull)
                .distinct()
                .collect(Collectors.toList());

        if (discs.size() < 2) {
            return Collections.emptyMap();
        }

        Map<Integer, String> discTitleMap = new HashMap<>();

        if (discTitles != null && !discTitles.isEmpty()) {
            discTitles.forEach(it -> {
                var disc = it.getDisc();
                var title = it.getTitle();

                if (disc == null || title == null || title.isBlank()) {
                    return;
                }

                var discTitle = context.getString(R.string.disc_titlefull, disc.toString(), title);

                discTitleMap.put(disc, discTitle);
            });
        }

        discs.forEach(disc -> discTitleMap.computeIfAbsent(disc, it -> context.getString(R.string.disc_titleless, it.toString())));

        return discTitleMap;
    }

    /**
     * Number of tracks in an artist's Instant Mix, or 0 when the artist does not qualify for one
     * (fewer than two albums or too few tracks). Shared by the browse node and the voice path.
     */
    static int instantMixTrackCount(int albumCount, int totalTracks) {
        if (albumCount < 2 || totalTracks < ConstantsAA.MIN_TRACKS_SMALL_MIX) return 0;
        if (totalTracks >= ConstantsAA.MIN_TRACKS_LARGE_MIX) return ConstantsAA.NUMBER_OF_TRACKS_IN_LARGE_MIX;
        if (totalTracks >= ConstantsAA.MIN_TRACKS_MEDIUM_MIX) return ConstantsAA.NUMBER_OF_TRACKS_IN_MEDIUM_MIX;
        return ConstantsAA.NUMBER_OF_TRACKS_IN_SMALL_MIX;
    }

    public ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> getArtistAlbum(String prefix, String id) {
        return savedOrServer(() -> savedArtistAlbumItems(prefix, id), () -> getArtistAlbumFromServer(prefix, id));
    }

    private ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> getArtistAlbumFromServer(String prefix, String id) {
        final SettableFuture<LibraryResult<ImmutableList<MediaItem>>> listenableFuture = SettableFuture.create();

        App.getSubsonicClientInstance(false)
                .getBrowsingClient()
                .getArtist(id)
                .enqueue(new Callback<ApiResponse>() {
                    @Override
                    public void onResponse(@NonNull Call<ApiResponse> call, @NonNull Response<ApiResponse> response) {
                        SubsonicResponse subsonicResponse = getSubsonicResponseOrNull(response);
                        if (response.isSuccessful() && subsonicResponse != null && subsonicResponse.getArtist() != null && subsonicResponse.getArtist().getAlbums() != null) {

                            List<AlbumID3> albums = response.body().getSubsonicResponse().getArtist().getAlbums();

                            List<MediaItem> mediaItems = new ArrayList<>();
                            int totalTracks = 0;

                            for (AlbumID3 album : albums) {
                                if (album.getSongCount() != null) {
                                    totalTracks += album.getSongCount();
                                }

                                MediaItem mediaItem = createAlbum(
                                        album.getName(),
                                        album.getArtist(),
                                        album.getGenre(),
                                        prefix + album.getId(),
                                        false,
                                        album.getCoverArtId()
                                );
                                mediaItems.add(mediaItem);
                            }

                            int numberOfTracks = instantMixTrackCount(albums.size(), totalTracks);
                            if (numberOfTracks > 0) {
                                ArtistID3 artist = response.body().getSubsonicResponse().getArtist();
                                MediaItem instantMixItem = createAlbum(
                                        AppLocale.INSTANCE.localized(App.getContext()).getString(R.string.aa_instant_mix),
                                        AppLocale.INSTANCE.localized(App.getContext()).getString(R.string.aa_by_app),
                                        AppLocale.INSTANCE.localized(App.getContext()).getString(R.string.aa_instant_mix),
                                        ConstantsAA.INSTANTMIX_SOURCE + "[" + numberOfTracks + "]" + id,
                                        true,
                                        artist.getCoverArtId()
                                );
                                mediaItems.add(0, instantMixItem);
                            }

                            LibraryResult<ImmutableList<MediaItem>> libraryResult = LibraryResult.ofItemList(ImmutableList.copyOf(mediaItems), null);

                            listenableFuture.set(libraryResult);
                        } else {
                            listenableFuture.set(ResponseClassifier.emptyOrError(response));
                        }
                    }

                    @Override
                    public void onFailure(@NonNull Call<ApiResponse> call, @NonNull Throwable t) {
                        listenableFuture.setException(t);
                    }
                });

        return listenableFuture;
    }

    public ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> getInstantMix(String artistId, int count) {
        final SettableFuture<LibraryResult<ImmutableList<MediaItem>>> listenableFuture = SettableFuture.create();

        Log.d(TAG, "Instant Mix: Starting for artistId=" + artistId + " for " + count + " tracks");

        App.getSubsonicClientInstance(false)
                .getBrowsingClient()
                .getArtist(artistId)
                .enqueue(new Callback<ApiResponse>() {
                    @Override
                    public void onResponse(@NonNull Call<ApiResponse> call, @NonNull Response<ApiResponse> response) {
                        if (response.isSuccessful()
                                && response.body() != null
                                && response.body().getSubsonicResponse().getArtist() != null
                                && response.body().getSubsonicResponse().getArtist().getAlbums() != null) {

                            List<AlbumID3> albums = new ArrayList<>(
                                    response.body().getSubsonicResponse().getArtist().getAlbums()
                            );
                            Log.d(TAG, "Instant Mix: Found " + albums.size() + " albums");

                            queueInstantMixOpener(artistId, count, albums, listenableFuture);
                        } else {
                            Log.e(TAG, "Instant Mix: Failed to retrieve artist albums for artistId=" + artistId);
                            listenableFuture.set(ResponseClassifier.emptyOrError(response));
                        }
                    }
                    @Override
                    public void onFailure(@NonNull Call<ApiResponse> call, @NonNull Throwable t) {
                        Log.e(TAG, "Instant Mix: Network failure: " + t.getMessage());
                        listenableFuture.setException(t);
                    }
                });

        return listenableFuture;
    }

    public ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> getInstantMix(String artistId) {
        final SettableFuture<LibraryResult<ImmutableList<MediaItem>>> listenableFuture = SettableFuture.create();

        Log.d(TAG, "Instant Mix: Starting for artistId=" + artistId + " with library-based track count");

        App.getSubsonicClientInstance(false)
                .getBrowsingClient()
                .getArtist(artistId)
                .enqueue(new Callback<ApiResponse>() {
                    @Override
                    public void onResponse(@NonNull Call<ApiResponse> call, @NonNull Response<ApiResponse> response) {
                        if (response.isSuccessful()
                                && response.body() != null
                                && response.body().getSubsonicResponse().getArtist() != null
                                && response.body().getSubsonicResponse().getArtist().getAlbums() != null
                                && !response.body().getSubsonicResponse().getArtist().getAlbums().isEmpty()) {

                            List<AlbumID3> albums = new ArrayList<>(
                                    response.body().getSubsonicResponse().getArtist().getAlbums()
                            );

                            int totalTracks = 0;
                            for (AlbumID3 album : albums) {
                                if (album.getSongCount() != null) {
                                    totalTracks += album.getSongCount();
                                }
                            }

                            int count = instantMixTrackCount(albums.size(), totalTracks);
                            if (count > 0) {
                                queueInstantMixOpener(artistId, count, albums, listenableFuture);
                            } else {
                                // Artist doesn't qualify for an Instant Mix: queue one of its albums in random order
                                AlbumID3 album = albums.get(new Random().nextInt(albums.size()));
                                queueAlbumShuffled(album.getId(), listenableFuture);
                            }
                        } else {
                            Log.e(TAG, "Instant Mix: Failed to retrieve artist albums for artistId=" + artistId);
                            listenableFuture.set(ResponseClassifier.emptyOrError(response));
                        }
                    }
                    @Override
                    public void onFailure(@NonNull Call<ApiResponse> call, @NonNull Throwable t) {
                        Log.e(TAG, "Instant Mix: Network failure: " + t.getMessage());
                        listenableFuture.setException(t);
                    }
                });

        return listenableFuture;
    }

    private void queueInstantMixOpener(String artistId, int count, List<AlbumID3> albums,
                                       SettableFuture<LibraryResult<ImmutableList<MediaItem>>> listenableFuture) {
        if (albums.isEmpty()) {
            Log.e(TAG, "Instant Mix: Artist " + artistId + " has no albums");
            listenableFuture.set(LibraryResult.ofItemList(ImmutableList.of(), null));
            return;
        }

        Random random = new Random();
        Collections.shuffle(albums, random);

        // Fetch just the first album to get the first track
        AlbumID3 firstAlbum = albums.get(0);
        App.getSubsonicClientInstance(false)
                .getBrowsingClient()
                .getAlbum(firstAlbum.getId())
                .enqueue(new Callback<ApiResponse>() {
                    @Override
                    public void onResponse(@NonNull Call<ApiResponse> call, @NonNull Response<ApiResponse> response) {
                        if (response.isSuccessful()
                                && response.body() != null
                                && response.body().getSubsonicResponse().getAlbum() != null
                                && response.body().getSubsonicResponse().getAlbum().getSongs() != null
                                && !response.body().getSubsonicResponse().getAlbum().getSongs().isEmpty()) {

                            List<Child> songs = response.body().getSubsonicResponse().getAlbum().getSongs();
                            Child firstTrack = pickOpener(songs, random);

                            Log.d(TAG, "Instant Mix: First track: " + firstTrack.getTitle());

                            setChildrenMetadata(List.of(firstTrack));

                            // Tag parent_id with artistId so handle() can resume the mix
                            MediaItem mediaItem = MappingUtil.mapMediaItem(firstTrack,
                                    ConstantsAA.INSTANTMIX_SOURCE + "[" + count + "]" + artistId);

                            listenableFuture.set(LibraryResult.ofItemList(
                                    ImmutableList.of(mediaItem), null));
                        } else {
                            Log.e(TAG, "Instant Mix: Failed to fetch first album");
                            listenableFuture.set(ResponseClassifier.emptyOrError(response));
                        }
                    }
                    @Override
                    public void onFailure(@NonNull Call<ApiResponse> call, @NonNull Throwable t) {
                        Log.e(TAG, "Instant Mix: Failed to fetch first album: " + t.getMessage());
                        listenableFuture.setException(t);
                    }
                });
    }

    private void queueAlbumShuffled(String albumId,
                                    SettableFuture<LibraryResult<ImmutableList<MediaItem>>> listenableFuture) {
        App.getSubsonicClientInstance(false)
                .getBrowsingClient()
                .getAlbum(albumId)
                .enqueue(new Callback<ApiResponse>() {
                    @Override
                    public void onResponse(@NonNull Call<ApiResponse> call, @NonNull Response<ApiResponse> response) {
                        if (response.isSuccessful() && response.body() != null && response.body().getSubsonicResponse().getAlbum() != null && response.body().getSubsonicResponse().getAlbum().getSongs() != null) {
                            List<Child> tracks = new ArrayList<>(response.body().getSubsonicResponse().getAlbum().getSongs());
                            // The shuffled album stands in for an instant mix: the minimum star rating setting applies.
                            MusicUtil.ratingFilter(tracks);
                            Collections.shuffle(tracks);

                            setChildrenMetadata(tracks);

                            List<MediaItem> mediaItems = MappingUtil.mapMediaItems(tracks, ConstantsAA.QUEUE_CACHED_SOURCE);

                            listenableFuture.set(LibraryResult.ofItemList(ImmutableList.copyOf(mediaItems), null));
                        } else {
                            listenableFuture.set(ResponseClassifier.emptyOrError(response));
                        }
                    }

                    @Override
                    public void onFailure(@NonNull Call<ApiResponse> call, @NonNull Throwable t) {
                        listenableFuture.setException(t);
                    }
                });
    }

    public ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> getPlaylistSongs(String id) {
        return savedOrServer(() -> savedPlaylistSongItems(id), () -> getPlaylistSongsFromServer(id));
    }

    private ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> getPlaylistSongsFromServer(String id) {
        final SettableFuture<LibraryResult<ImmutableList<MediaItem>>> listenableFuture = SettableFuture.create();

        App.getSubsonicClientInstance(false)
                .getPlaylistClient()
                .getPlaylist(id)
                .enqueue(new Callback<ApiResponse>() {
                    @Override
                    public void onResponse(@NonNull Call<ApiResponse> call, @NonNull Response<ApiResponse> response) {
                        SubsonicResponse subsonicResponse = getSubsonicResponseOrNull(response);
                        if (response.isSuccessful() && subsonicResponse != null && subsonicResponse.getPlaylist() != null && subsonicResponse.getPlaylist().getEntries() != null) {
                            List<Child> tracks = response.body().getSubsonicResponse().getPlaylist().getEntries();

                            if( !Preferences.isAndroidAutoShufflePlaylistsEnabled() ) {
                                tracks = tracks.subList(0, Math.min(ConstantsAA.MAX_ITEMS, tracks.size()));
                            }
                            else {
                                MusicUtil.ratingFilter(tracks);
                                Collections.shuffle(tracks);
                                tracks = tracks.subList(0, Math.min(ConstantsAA.MAX_SHUFFLE_ITEMS, tracks.size()));
                            }

                            setChildrenMetadata(tracks);

                            List<MediaItem> mediaItems = MappingUtil.mapMediaItems(tracks, ConstantsAA.QUEUE_CACHED_SOURCE);

                            LibraryResult<ImmutableList<MediaItem>> libraryResult = LibraryResult.ofItemList(ImmutableList.copyOf(mediaItems), null);

                            listenableFuture.set(libraryResult);
                        } else {
                            listenableFuture.set(ResponseClassifier.emptyOrError(response));
                        }
                    }

                    @Override
                    public void onFailure(@NonNull Call<ApiResponse> call, @NonNull Throwable t) {
                        listenableFuture.setException(t);
                    }
                });

        return listenableFuture;
    }

    public ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> getMadeForYou(String mixType, int count) {
        final SettableFuture<LibraryResult<ImmutableList<MediaItem>>> listenableFuture = SettableFuture.create();

        App.getSubsonicClientInstance(false)
                .getAlbumSongListClient()
                .getAlbumList2("recent", ConstantsAA.NUMBER_OF_RECENT_ALBUMS_FOR_MIX, 0, null, null)
                .enqueue(new Callback<ApiResponse>() {
                    @Override
                    public void onResponse(@NonNull Call<ApiResponse> call, @NonNull Response<ApiResponse> response) {
                        if (response.isSuccessful()
                                && response.body() != null
                                && response.body().getSubsonicResponse().getAlbumList2() != null
                                && response.body().getSubsonicResponse().getAlbumList2().getAlbums() != null) {
                            List<AlbumID3> recentAlbums = new ArrayList<>(
                                    response.body().getSubsonicResponse().getAlbumList2().getAlbums());
                            Log.d(TAG, "MadeForYou: recent albums loaded: " + recentAlbums.size());

                            if (recentAlbums.isEmpty()) {
                                Log.w(TAG, "MadeForYou: No recent albums, falling back to random song");
                                fallbackToFirstRandomSong(mixType, count, listenableFuture);
                                return;
                            }

                            Random random = new Random();
                            Collections.shuffle(recentAlbums, random);

                            // Fetch just the first album to get the first track
                            AlbumID3 firstAlbum = recentAlbums.get(0);
                            App.getSubsonicClientInstance(false)
                                    .getBrowsingClient()
                                    .getAlbum(firstAlbum.getId())
                                    .enqueue(new Callback<ApiResponse>() {
                                        @Override
                                        public void onResponse(@NonNull Call<ApiResponse> call, @NonNull Response<ApiResponse> response) {
                                            if (response.isSuccessful()
                                                    && response.body() != null
                                                    && response.body().getSubsonicResponse().getAlbum() != null
                                                    && response.body().getSubsonicResponse().getAlbum().getSongs() != null
                                                    && !response.body().getSubsonicResponse().getAlbum().getSongs().isEmpty()) {

                                                List<Child> songs = response.body().getSubsonicResponse().getAlbum().getSongs();
                                                Child firstTrack = pickOpener(songs, random);

                                                Log.d(TAG, "MadeForYou: First track: " + firstTrack.getTitle());

                                                setChildrenMetadata(List.of(firstTrack));

                                                // Tag parent_id with mixType so handle() can resume the mix
                                                MediaItem mediaItem = MappingUtil.mapMediaItem(firstTrack,
                                                        ConstantsAA.MADE_FOR_YOU_SOURCE+ "[" + count + "]"  + mixType);

                                                listenableFuture.set(LibraryResult.ofItemList(
                                                        ImmutableList.of(mediaItem), null));
                                            } else {
                                                Log.e(TAG, "MadeForYou: Failed to fetch first album");
                                                fallbackToFirstRandomSong(mixType, count, listenableFuture);                                            }
                                        }
                                        @Override
                                        public void onFailure(@NonNull Call<ApiResponse> call, @NonNull Throwable t) {
                                            Log.e(TAG, "MadeForYou: Failed to fetch first album: " + t.getMessage());
                                            listenableFuture.setException(t);
                                        }
                                    });
                        } else {
                            Log.w(TAG, "MadeForYou: Recent albums failed, falling back to random songs");
                            fallbackToFirstRandomSong(mixType, count, listenableFuture);
                        }
                    }

                    @Override
                    public void onFailure(@NonNull Call<ApiResponse> call, @NonNull Throwable t) {
                        Log.e(TAG, "MadeForYou: Failed to fetch recent albums: " + t.getMessage());
                        listenableFuture.setException(t);
                    }
                });

        return listenableFuture;
    }

    private void fallbackToFirstRandomSong(
            String mixType,
            int count,
            SettableFuture<LibraryResult<ImmutableList<MediaItem>>> listenableFuture) {

        App.getSubsonicClientInstance(false)
                .getAlbumSongListClient()
                .getRandomSongs(1, null, null)
                .enqueue(new Callback<ApiResponse>() {
                    @Override
                    public void onResponse(@NonNull Call<ApiResponse> call, @NonNull Response<ApiResponse> response) {
                        if (response.isSuccessful()
                                && response.body() != null
                                && response.body().getSubsonicResponse().getRandomSongs() != null
                                && response.body().getSubsonicResponse().getRandomSongs().getSongs() != null
                                && !response.body().getSubsonicResponse().getRandomSongs().getSongs().isEmpty()) {

                            List<Child> songs = response.body().getSubsonicResponse().getRandomSongs().getSongs();
                            Child firstTrack = songs.get(0);

                            Log.d(TAG, "MadeForYou: Fallback first track: " + firstTrack.getTitle());

                            setChildrenMetadata(List.of(firstTrack));

                            MediaItem mediaItem = MappingUtil.mapMediaItem(firstTrack,
                                    ConstantsAA.MADE_FOR_YOU_SOURCE + "[" + count + "]" + mixType);

                            listenableFuture.set(LibraryResult.ofItemList(
                                    ImmutableList.of(mediaItem), null));
                        } else {
                            listenableFuture.set(ResponseClassifier.emptyOrError(response));
                        }
                    }
                    @Override
                    public void onFailure(@NonNull Call<ApiResponse> call, @NonNull Throwable t) {
                        Log.e(TAG, "MadeForYou: Fallback random song failed: " + t.getMessage());
                        listenableFuture.setException(t);
                    }
                });
    }

    public ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> search(String query, String albumPrefix, String artistPrefix) {
        final SettableFuture<LibraryResult<ImmutableList<MediaItem>>> listenableFuture = SettableFuture.create();

        App.getSubsonicClientInstance(false)
                .getSearchingClient()
                .search3(query, 20, 0, 20, 0, 20, 0)
                .enqueue(new Callback<ApiResponse>() {
                    @Override
                    public void onResponse(@NonNull Call<ApiResponse> call, @NonNull Response<ApiResponse> response) {
                        SubsonicResponse subsonicResponse = getSubsonicResponseOrNull(response);
                        if (response.isSuccessful() && subsonicResponse != null && subsonicResponse.getSearchResult3() != null) {
                            List<MediaItem> artistItems = new ArrayList<>();
                            List<MediaItem> albumItems = new ArrayList<>();
                            List<MediaItem> songItems = new ArrayList<>();

                            if (response.body().getSubsonicResponse().getSearchResult3().getArtists() != null) {
                                for (ArtistID3 artist : response.body().getSubsonicResponse().getSearchResult3().getArtists()) {

                                    MediaItem mediaItem = createArtist(
                                            artist.getName(),
                                            artistPrefix + artist.getId(),
                                            Preferences.isAndroidAutoAlbumViewEnabled(),
                                            artist.getCoverArtId()
                                    );
                                    artistItems.add(mediaItem);
                                }
                            }

                            if (response.body().getSubsonicResponse().getSearchResult3().getAlbums() != null) {
                                for (AlbumID3 album : response.body().getSubsonicResponse().getSearchResult3().getAlbums()) {
                                    MediaItem mediaItem = createAlbum(
                                            album.getName(),
                                            album.getArtist(),
                                            album.getGenre(),
                                            albumPrefix + album.getId(),
                                            false,
                                            album.getCoverArtId()
                                    );
                                    albumItems.add(mediaItem);
                                }
                            }

                            if (response.body().getSubsonicResponse().getSearchResult3().getSongs() != null) {
                                List<Child> tracks = response.body().getSubsonicResponse().getSearchResult3().getSongs();
                                setChildrenMetadata(tracks);
                                songItems.addAll(MappingUtil.mapMediaItems(tracks));
                            }

                            List<MediaItem> mediaItems = groupSearchResults(AppLocale.INSTANCE.localized(App.getContext()), artistItems, albumItems, songItems);

                            LibraryResult<ImmutableList<MediaItem>> libraryResult = LibraryResult.ofItemList(ImmutableList.copyOf(mediaItems), null);

                            listenableFuture.set(libraryResult);
                        } else {
                            listenableFuture.set(ResponseClassifier.emptyOrError(response));
                        }
                    }

                    @Override
                    public void onFailure(@NonNull Call<ApiResponse> call, @NonNull Throwable t) {
                        listenableFuture.setException(t);
                    }
                });

        return listenableFuture;
    }

    @OptIn(markerClass = UnstableApi.class)
    public void setChildrenMetadata(List<Child> children) {
        long timestamp = System.currentTimeMillis();
        ArrayList<SessionMediaItem> sessionMediaItems = new ArrayList<>();

        for (Child child : children) {
            SessionMediaItem sessionMediaItem = new SessionMediaItem(child);
            sessionMediaItem.setTimestamp(timestamp);
            sessionMediaItems.add(sessionMediaItem);
        }

        InsertAllThreadSafe insertAll = new InsertAllThreadSafe(sessionMediaItemDao, sessionMediaItems);
        Thread thread = new Thread(insertAll);
        thread.start();
    }

    @OptIn(markerClass = UnstableApi.class)
    public void setPodcastEpisodesMetadata(List<PodcastEpisode> podcastEpisodes) {
        long timestamp = System.currentTimeMillis();
        ArrayList<SessionMediaItem> sessionMediaItems = new ArrayList<>();

        for (PodcastEpisode podcastEpisode : podcastEpisodes) {
            SessionMediaItem sessionMediaItem = new SessionMediaItem(podcastEpisode);
            sessionMediaItem.setTimestamp(timestamp);
            sessionMediaItems.add(sessionMediaItem);
        }

        InsertAllThreadSafe insertAll = new InsertAllThreadSafe(sessionMediaItemDao, sessionMediaItems);
        Thread thread = new Thread(insertAll);
        thread.start();
    }

    @OptIn(markerClass = UnstableApi.class)
    public void setInternetRadioStationsMetadata(List<InternetRadioStation> internetRadioStations) {
        long timestamp = System.currentTimeMillis();
        ArrayList<SessionMediaItem> sessionMediaItems = new ArrayList<>();

        for (InternetRadioStation internetRadioStation : internetRadioStations) {
            SessionMediaItem sessionMediaItem = new SessionMediaItem(internetRadioStation);
            sessionMediaItem.setTimestamp(timestamp);
            sessionMediaItems.add(sessionMediaItem);
        }

        InsertAllThreadSafe insertAll = new InsertAllThreadSafe(sessionMediaItemDao, sessionMediaItems);
        Thread thread = new Thread(insertAll);
        thread.start();
    }

    public SessionMediaItem getSessionMediaItem(String id) {
        SessionMediaItem sessionMediaItem = null;

        GetMediaItemThreadSafe getMediaItemThreadSafe = new GetMediaItemThreadSafe(sessionMediaItemDao, id);
        Thread thread = new Thread(getMediaItemThreadSafe);
        thread.start();

        try {
            thread.join();
            sessionMediaItem = getMediaItemThreadSafe.getSessionMediaItem();
        } catch (InterruptedException e) {
            e.printStackTrace();
        }

        return sessionMediaItem;
    }

    public List<MediaItem> getMetadatas(long timestamp) {
        List<MediaItem> mediaItems = Collections.emptyList();

        GetMediaItemsThreadSafe getMediaItemsThreadSafe = new GetMediaItemsThreadSafe(sessionMediaItemDao, timestamp);
        Thread thread = new Thread(getMediaItemsThreadSafe);
        thread.start();

        try {
            thread.join();
            mediaItems = getMediaItemsThreadSafe.getMediaItems();
        } catch (InterruptedException e) {
            e.printStackTrace();
        }

        return mediaItems;
    }

    public void deleteMetadata() {
        DeleteAllThreadSafe delete = new DeleteAllThreadSafe(sessionMediaItemDao);
        Thread thread = new Thread(delete);
        thread.start();
    }

    private static MediaItem createGenre(String name, String prefix) {
        MediaMetadata mediaMetadata = new MediaMetadata.Builder()
                .setTitle(name)
                .setIsBrowsable(true)
                .setIsPlayable(false)
                .setMediaType(MediaMetadata.MEDIA_TYPE_PLAYLIST)
                .build();

        return new MediaItem.Builder()
                .setMediaId(prefix + name)
                .setMediaMetadata(mediaMetadata)
                .setUri("")
                .build();
    }

    /**
     * The genres for the car's browser: the server's list online, the saved genres while the server cannot be
     * asked or when the request fails. Voice keeps calling [getGenres], which only asks the server.
     */
    public ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> getGenresForBrowsing(String prefix) {
        return savedOrServer(() -> savedGenreItems(prefix), () -> getGenres(prefix));
    }

    private List<MediaItem> savedGenreItems(String prefix) {
        String server = savedServer();
        if (server == null) return new ArrayList<>();
        List<Genre> genres = new ArrayList<>(savedLibrary.genres(server));
        genres.sort((g1, g2) -> nameOf(g1.getGenre()).compareToIgnoreCase(nameOf(g2.getGenre())));
        List<MediaItem> items = new ArrayList<>();
        for (Genre genre : genres) {
            String name = genre.getGenre();
            if (name == null || name.trim().isEmpty()) continue;
            items.add(createGenre(name, prefix));
        }
        return items;
    }

    /**
     * A genre's songs for the car's browser: the server's answer online, the genre's downloaded songs while the
     * server cannot be asked or when the request fails. Voice keeps calling [getSongsByGenre], which only asks
     * the server.
     */
    public ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> getSongsByGenreForBrowsing(String genre, int count, boolean shuffle) {
        return savedOrServer(() -> savedGenreSongItems(genre, shuffle), () -> getSongsByGenre(genre, count, shuffle));
    }

    private List<MediaItem> savedGenreSongItems(String genre, boolean shuffle) {
        String server = savedServer();
        if (server == null) return new ArrayList<>();
        List<Child> songs = new ArrayList<>(savedLibrary.genreSongs(server, genre));
        songs = cutSongs(songs, shuffle);
        setChildrenMetadata(songs);
        return MappingUtil.mapMediaItems(songs, ConstantsAA.QUEUE_CACHED_SOURCE);
    }

    public ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> getGenres(String prefix) {
        final SettableFuture<LibraryResult<ImmutableList<MediaItem>>> listenableFuture = SettableFuture.create();

        App.getSubsonicClientInstance(false)
                .getBrowsingClient()
                .getGenres()
                .enqueue(new Callback<ApiResponse>() {
                    @Override
                    public void onResponse(@NonNull Call<ApiResponse> call, @NonNull Response<ApiResponse> response) {
                        if (response.isSuccessful() && response.body() != null && response.body().getSubsonicResponse().getGenres() != null && response.body().getSubsonicResponse().getGenres().getGenres() != null) {
                            List<Genre> genres = response.body().getSubsonicResponse().getGenres().getGenres();

                            // Sort genres alphabetically by name
                            genres.sort((g1, g2) -> {
                                String name1 = g1.getGenre() != null ? g1.getGenre() : "";
                                String name2 = g2.getGenre() != null ? g2.getGenre() : "";
                                return name1.compareToIgnoreCase(name2);
                            });

                            List<MediaItem> mediaItems = new ArrayList<>();

                            for (Genre genre : genres) {
                                mediaItems.add(createGenre(genre.getGenre(), prefix));
                            }

                            LibraryResult<ImmutableList<MediaItem>> libraryResult = LibraryResult.ofItemList(ImmutableList.copyOf(mediaItems), null);

                            listenableFuture.set(libraryResult);
                        } else {
                            listenableFuture.set(ResponseClassifier.emptyOrError(response));
                        }
                    }

                    @Override
                    public void onFailure(@NonNull Call<ApiResponse> call, @NonNull Throwable t) {
                        listenableFuture.setException(t);
                    }
                });

        return listenableFuture;
    }

    public ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> getSongsByGenre(String genre, int count, boolean shuffle) {
        final SettableFuture<LibraryResult<ImmutableList<MediaItem>>> listenableFuture = SettableFuture.create();

        // Where the server ignores the genre of getRandomSongs (LMS), the shuffle takes the genre's songs and mixes them here.
        final boolean random = shuffle && !randomSongsIgnoreGenre.getAsBoolean();
        Call<ApiResponse> call;
        if (random) {
            call = App.getSubsonicClientInstance(false)
                    .getAlbumSongListClient()
                    .getRandomSongs(count, null, null, genre);
        } else {
            call = App.getSubsonicClientInstance(false)
                    .getAlbumSongListClient()
                    .getSongsByGenre(genre, count, 0);
        }

        call.enqueue(new Callback<ApiResponse>() {
            @Override
            public void onResponse(@NonNull Call<ApiResponse> call, @NonNull Response<ApiResponse> response) {
                if (response.isSuccessful() && response.body() != null) {
                    List<com.gesaracino.cithara.subsonic.models.Child> songs;
                    if (random) {
                        songs = response.body().getSubsonicResponse().getRandomSongs() != null
                                ? response.body().getSubsonicResponse().getRandomSongs().getSongs()
                                : null;
                    } else {
                        songs = response.body().getSubsonicResponse().getSongsByGenre() != null
                                ? response.body().getSubsonicResponse().getSongsByGenre().getSongs()
                                : null;
                    }

                    if (songs != null) {
                        // Only the shuffled genre list is a mix; the plain one is the genre's songs as the server lists them.
                        if (shuffle) MusicUtil.ratingFilter(songs);
                        if (shuffle && !random) {
                            songs = new ArrayList<>(songs);
                            Collections.shuffle(songs);
                        }
                        setChildrenMetadata(songs);
                        List<MediaItem> mediaItems = MappingUtil.mapMediaItems(songs, ConstantsAA.QUEUE_CACHED_SOURCE);
                        LibraryResult<ImmutableList<MediaItem>> libraryResult = LibraryResult.ofItemList(ImmutableList.copyOf(mediaItems), null);
                        listenableFuture.set(libraryResult);
                    } else {
                        listenableFuture.set(ResponseClassifier.emptyOrError(response));
                    }
                } else {
                    listenableFuture.set(ResponseClassifier.emptyOrError(response));
                }
            }

            @Override
            public void onFailure(@NonNull Call<ApiResponse> call, @NonNull Throwable t) {
                listenableFuture.setException(t);
            }
        });

        return listenableFuture;
    }

    public ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> getSongsByGenre(String genre, int count) {
        return getSongsByGenre(genre, count, false);
    }

    private static class GetMediaItemThreadSafe implements Runnable {
        private final SessionMediaItemDao sessionMediaItemDao;
        private final String id;

        private SessionMediaItem sessionMediaItem;

        public GetMediaItemThreadSafe(SessionMediaItemDao sessionMediaItemDao, String id) {
            this.sessionMediaItemDao = sessionMediaItemDao;
            this.id = id;
        }

        @Override
        public void run() {
            sessionMediaItem = sessionMediaItemDao.get(id);
        }

        public SessionMediaItem getSessionMediaItem() {
            return sessionMediaItem;
        }
    }

    @OptIn(markerClass = UnstableApi.class)
    private static class GetMediaItemsThreadSafe implements Runnable {
        private final SessionMediaItemDao sessionMediaItemDao;
        private final Long timestamp;
        private final List<MediaItem> mediaItems = new ArrayList<>();

        public GetMediaItemsThreadSafe(SessionMediaItemDao sessionMediaItemDao, Long timestamp) {
            this.sessionMediaItemDao = sessionMediaItemDao;
            this.timestamp = timestamp;
        }

        @Override
        public void run() {
            List<SessionMediaItem> sessionMediaItems = sessionMediaItemDao.get(timestamp);
            sessionMediaItems.forEach(sessionMediaItem -> mediaItems.add(sessionMediaItem.getMediaItem()));
        }

        public List<MediaItem> getMediaItems() {
            return mediaItems;
        }
    }

    private static class InsertAllThreadSafe implements Runnable {
        private final SessionMediaItemDao sessionMediaItemDao;
        private final List<SessionMediaItem> sessionMediaItems;

        public InsertAllThreadSafe(SessionMediaItemDao sessionMediaItemDao, List<SessionMediaItem> sessionMediaItems) {
            this.sessionMediaItemDao = sessionMediaItemDao;
            this.sessionMediaItems = sessionMediaItems;
        }

        @Override
        public void run() {
            sessionMediaItemDao.insertAll(sessionMediaItems);
        }
    }

    private static class DeleteAllThreadSafe implements Runnable {
        private final SessionMediaItemDao sessionMediaItemDao;

        public DeleteAllThreadSafe(SessionMediaItemDao sessionMediaItemDao) {
            this.sessionMediaItemDao = sessionMediaItemDao;
        }

        @Override
        public void run() {
            sessionMediaItemDao.deleteAll();
        }
    }
}
