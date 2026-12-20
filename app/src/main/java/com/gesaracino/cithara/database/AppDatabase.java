package com.gesaracino.cithara.database;

import android.content.Context;

import androidx.media3.common.util.UnstableApi;
import androidx.room.AutoMigration;
import androidx.room.Database;
import androidx.room.Room;
import androidx.room.RoomDatabase;
import androidx.room.TypeConverters;

import com.gesaracino.cithara.App;
import com.gesaracino.cithara.database.outbox.OutboxDao;
import com.gesaracino.cithara.database.outbox.ServerMutationDao;
import com.gesaracino.cithara.database.outbox.OutboxEntry;
import com.gesaracino.cithara.database.userstate.EffectiveRating;
import com.gesaracino.cithara.database.userstate.Migration34To35Spec;
import com.gesaracino.cithara.database.userstate.UserItemStateDao;
import com.gesaracino.cithara.database.userstate.UserItemStateEntity;
import com.gesaracino.cithara.database.converter.DateConverters;
import com.gesaracino.cithara.database.converter.StringListConverter;
import com.gesaracino.cithara.database.dao.ChronologyDao;
import com.gesaracino.cithara.database.dao.DownloadDao;
import com.gesaracino.cithara.database.dao.FavoriteDao;
import com.gesaracino.cithara.database.dao.InternetRadioStationDao;
import com.gesaracino.cithara.database.dao.LyricsDao;
import com.gesaracino.cithara.database.dao.PendingPlayDao;
import com.gesaracino.cithara.database.dao.PinnedPlaylistDao;
import com.gesaracino.cithara.database.dao.SyncedPlaylistDao;
import com.gesaracino.cithara.database.dao.PlaylistDao;
import com.gesaracino.cithara.database.dao.PlaylistSongDao;
import com.gesaracino.cithara.database.dao.QueueDao;
import com.gesaracino.cithara.database.dao.RecentSearchDao;
import com.gesaracino.cithara.database.dao.ServerDao;
import com.gesaracino.cithara.database.dao.SessionMediaItemDao;
import com.gesaracino.cithara.database.migration.ChronologyPlayMigration;
import com.gesaracino.cithara.database.migration.ChronologyServerScopeMigration;
import com.gesaracino.cithara.database.migration.Migration35To36Spec;
import com.gesaracino.cithara.database.migration.PlaylistServerScopeSpec;
import com.gesaracino.cithara.database.library.dao.LibraryAlbumDao;
import com.gesaracino.cithara.database.library.dao.LibraryAlbumExtrasDao;
import com.gesaracino.cithara.database.library.dao.LibraryArtistDao;
import com.gesaracino.cithara.database.library.dao.LibraryArtistExtrasDao;
import com.gesaracino.cithara.database.library.dao.LibraryGenreDao;
import com.gesaracino.cithara.database.library.dao.LibraryMaintenanceDao;
import com.gesaracino.cithara.database.library.dao.LibrarySavedSongListDao;
import com.gesaracino.cithara.database.library.dao.LibrarySongDao;
import com.gesaracino.cithara.database.library.dao.LibrarySyncStateDao;
import com.gesaracino.cithara.database.library.entity.LibraryAlbumEntity;
import com.gesaracino.cithara.database.library.entity.LibraryAlbumExtrasEntity;
import com.gesaracino.cithara.database.library.entity.LibraryAlbumListEntryEntity;
import com.gesaracino.cithara.database.library.entity.LibraryArtistEntity;
import com.gesaracino.cithara.database.library.entity.LibraryArtistExtrasEntity;
import com.gesaracino.cithara.database.library.entity.LibraryGenreEntity;
import com.gesaracino.cithara.database.library.entity.LibrarySavedSongListEntity;
import com.gesaracino.cithara.database.library.entity.LibraryArtistListEntryEntity;
import com.gesaracino.cithara.database.library.entity.LibrarySongEntity;
import com.gesaracino.cithara.database.library.entity.LibrarySyncStateEntity;
import com.gesaracino.cithara.model.Chronology;
import com.gesaracino.cithara.model.ChronologyPlay;
import com.gesaracino.cithara.model.Download;
import com.gesaracino.cithara.model.Favorite;
import com.gesaracino.cithara.model.InternetRadioStationCache;
import com.gesaracino.cithara.model.LyricsCache;
import com.gesaracino.cithara.model.PendingPlay;
import com.gesaracino.cithara.model.PinnedPlaylist;
import com.gesaracino.cithara.model.PlaylistSong;
import com.gesaracino.cithara.model.Queue;
import com.gesaracino.cithara.model.RecentSearch;
import com.gesaracino.cithara.model.Server;
import com.gesaracino.cithara.model.SessionMediaItem;
import com.gesaracino.cithara.model.SyncedPlaylist;
import com.gesaracino.cithara.subsonic.models.Playlist;
import com.gesaracino.cithara.util.Preferences;

@UnstableApi
@Database(
        version = 37,
        entities = {
            Queue.class,
            Server.class,
            RecentSearch.class,
            Download.class,
            Chronology.class,
            Favorite.class,
            SessionMediaItem.class,
            Playlist.class,
            PinnedPlaylist.class,
            LyricsCache.class,
            InternetRadioStationCache.class,
            PlaylistSong.class,
            SyncedPlaylist.class,
            LibraryAlbumEntity.class,
            LibraryAlbumListEntryEntity.class,
            LibrarySongEntity.class,
            LibrarySyncStateEntity.class,
            LibraryArtistEntity.class,
            LibraryArtistListEntryEntity.class,
            PendingPlay.class,
            LibraryArtistExtrasEntity.class,
            LibraryAlbumExtrasEntity.class,
            LibraryGenreEntity.class,
            LibrarySavedSongListEntity.class,
            ChronologyPlay.class,
            OutboxEntry.class,
            UserItemStateEntity.class,
        },
        views = {
            EffectiveRating.class,
        },
        autoMigrations = {
                @AutoMigration(from = 10, to = 11),
                @AutoMigration(from = 11, to = 12),
                @AutoMigration(from = 12, to = 13),
                @AutoMigration(from = 13, to = 14),
                @AutoMigration(from = 14, to = 15),
                @AutoMigration(from = 15, to = 16),
                @AutoMigration(from = 16, to = 17),
                @AutoMigration(from = 17, to = 18),
                @AutoMigration(from = 18, to = 19),
                @AutoMigration(from = 19, to = 20),
                @AutoMigration(from = 20, to = 21),
                @AutoMigration(from = 21, to = 22),
                @AutoMigration(from = 22, to = 23),
                @AutoMigration(from = 23, to = 24),
                @AutoMigration(from = 24, to = 25),
                @AutoMigration(from = 25, to = 26),
                @AutoMigration(from = 26, to = 27),
                @AutoMigration(from = 27, to = 28, spec = PlaylistServerScopeSpec.class),
                // 28 to 29 is the manual ChronologyServerScopeMigration. 29 to 30 adds playlist.readonly and puts
                // server_id into the key of internet_radio_station_cache (existing rows get ''), both by Room itself.
                @AutoMigration(from = 29, to = 30),
                // 30 to 31 adds the pending_play table (SYNC-003, the plays made while the server was out of reach). No existing table changes.
                @AutoMigration(from = 30, to = 31),
                // 31 to 32 adds the library_artist_extras table (the saved top songs, similar artists and biography of the artist page) and the library_album_extras table (the saved notes of the album page) and the library_genre table (the saved genres) and the library_saved_song_list table (the saved last pick of Home's Discovery). No existing table changes.
                @AutoMigration(from = 31, to = 32),
                @AutoMigration(from = 33, to = 34),
                // 34 to 35 adds the user_item_state table and the effective_rating view (ratings in one place) and deletes the old rating outbox rows; no data is carried over.
                @AutoMigration(from = 34, to = 35, spec = Migration34To35Spec.class),
                // 35 to 36 drops server.local_address: the app connects only to the server's address. Room rebuilds the table; every other column is kept.
                @AutoMigration(from = 35, to = 36, spec = Migration35To36Spec.class),
                // 36 to 37 adds the nullable favorite.refusal_code (a like the server definitively refused); existing rows get null.
                @AutoMigration(from = 36, to = 37),
                // 32 to 33 adds the chronology_play table (one row per play, for Home's "Your top songs") and fills it from chronology: the manual ChronologyPlayMigration, since an auto-migration cannot fill it.
        }
)
@TypeConverters({DateConverters.class, StringListConverter.class})
public abstract class AppDatabase extends RoomDatabase {
    private final static String DB_NAME = "tempo_db";
    private static AppDatabase instance;

    /**
     * Schema versions that have no migration path to the current version (OD-1).
     *
     * <p>Only versions before 10 qualify: the exported schemas and the auto-migrations start at 10.
     * A database opened at one of these versions is wiped and recreated. From version 10 on, a
     * missing migration is no longer papered over with a destructive fallback: Room throws, so the
     * gap fails loudly instead of silently deleting user data (downloads, queue, servers).
     *
     * <p>Every schema version bump must therefore ship with a {@code MigrationTestHelper} test.
     * Room rejects a version that is both a migration start and listed here, so never add a
     * version of 10 or later to this list.
     */
    static final int[] VERSIONS_WITHOUT_MIGRATION_PATH = {1, 2, 3, 4, 5, 6, 7, 8, 9};

    public static synchronized AppDatabase getInstance() {
        if (instance == null) {
            instance = build(App.getContext(), DB_NAME);
        }

        return instance;
    }

    /** Production configuration; also used by instrumented tests. */
    public static AppDatabase build(Context context, String name) {
        return Room.databaseBuilder(context, AppDatabase.class, name)
                .fallbackToDestructiveMigrationFrom(true, VERSIONS_WITHOUT_MIGRATION_PATH)
                .fallbackToDestructiveMigrationOnDowngrade(true)
                // @ProvidedAutoMigrationSpec: Room fails at runtime when an upgrade needs it and it is missing.
                .addAutoMigrationSpec(new PlaylistServerScopeSpec(() -> Preferences.getServerId()))
                // v28 to v29 is manual (S-5): an auto-migration cannot move the NULL chronology.server values. v32 to v33 is manual: it fills the new table.
                .addMigrations(ChronologyServerScopeMigration.INSTANCE, ChronologyPlayMigration.INSTANCE)
                .build();
    }

    public abstract OutboxDao outboxDao();

    public abstract UserItemStateDao userItemStateDao();

    public abstract ServerMutationDao serverMutationDao();

    public abstract com.gesaracino.cithara.database.outbox.PendingChangesDao pendingChangesDao();

    public abstract QueueDao queueDao();

    public abstract ServerDao serverDao();

    public abstract RecentSearchDao recentSearchDao();

    public abstract DownloadDao downloadDao();

    public abstract ChronologyDao chronologyDao();

    public abstract FavoriteDao favoriteDao();

    public abstract PendingPlayDao pendingPlayDao();

    public abstract SessionMediaItemDao sessionMediaItemDao();

    public abstract PlaylistDao playlistDao();

    public abstract com.gesaracino.cithara.database.dao.PlaylistCatalogueDao playlistCatalogueDao();

    public abstract PinnedPlaylistDao pinnedPlaylistDao();

    public abstract SyncedPlaylistDao syncedPlaylistDao();

    public abstract PlaylistSongDao playlistSongDao();

    public abstract LyricsDao lyricsDao();

    public abstract InternetRadioStationDao internetRadioStationDao();

    public abstract LibraryAlbumDao libraryAlbumDao();

    public abstract LibraryArtistDao libraryArtistDao();

    public abstract LibraryArtistExtrasDao libraryArtistExtrasDao();

    public abstract LibraryAlbumExtrasDao libraryAlbumExtrasDao();

    public abstract LibraryGenreDao libraryGenreDao();

    public abstract LibrarySavedSongListDao librarySavedSongListDao();

    public abstract LibrarySongDao librarySongDao();

    public abstract LibrarySyncStateDao librarySyncStateDao();

    public abstract LibraryMaintenanceDao libraryMaintenanceDao();
}
