package com.gesaracino.cithara.provider;

import android.content.ContentProvider;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.UriMatcher;
import android.database.Cursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.util.Base64;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.bumptech.glide.Glide;
import com.bumptech.glide.load.engine.DiskCacheStrategy;
import com.gesaracino.cithara.BuildConfig;
import com.gesaracino.cithara.glide.CoverFallback;
import com.gesaracino.cithara.glide.CustomGlideRequest;
import com.gesaracino.cithara.subsonic.media.MediaAnswerCheck;
import com.gesaracino.cithara.util.Preferences;
import com.gesaracino.cithara.util.RadioCoverArtDownloader;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;

public class AlbumArtContentProvider extends ContentProvider {
    public static final String AUTHORITY = BuildConfig.APPLICATION_ID + ".albumart.provider";
    public static final String ALBUM_ART = "albumArt";

    private static final UriMatcher uriMatcher = new UriMatcher(UriMatcher.NO_MATCH);

    static {
        uriMatcher.addURI(AUTHORITY, "albumArt/*", 1);
    }

    public static Uri contentUri(String artworkId) {
        return new Uri.Builder()
                .scheme(ContentResolver.SCHEME_CONTENT)
                .authority(AUTHORITY)
                .appendPath(ALBUM_ART)
                .appendPath(artworkId)
                .build();
    }

    @Nullable
    @Override
    public ParcelFileDescriptor openFile(@NonNull Uri uri, @NonNull String mode) throws FileNotFoundException {
        Context context = getContext();
        if (context == null) {
            throw new FileNotFoundException("Context is null");
        }
        String albumId = uri.getLastPathSegment();
        if (albumId == null) {
            throw new FileNotFoundException("No album ID in URI: " + uri);
        }

        File file = null;
        if (albumId.startsWith("rl_")) {
            File localFile = RadioCoverArtDownloader.getLocalCoverFile(albumId.substring("rl_".length()));
            if (localFile != null && localFile.exists()) {
                file = localFile;
            }
        } else {
            String artworkUrl;
            if (albumId.startsWith("ir_")) {
                String encodedUrl = albumId.substring("ir_".length());
                artworkUrl = new String(Base64.decode(encodedUrl, Base64.URL_SAFE | Base64.NO_WRAP));
            } else {
                artworkUrl = CustomGlideRequest.createUrl(albumId, Preferences.getPlayerImageSize());
            }

            try {
                var fileRequest = Glide.with(context)
                        .asFile()
                        .load(artworkUrl)
                        .diskCacheStrategy(DiskCacheStrategy.DATA);
                if (Preferences.isDataSavingMode()) {
                    fileRequest = fileRequest.onlyRetrieveFromCache(true);
                }
                try {
                    file = fileRequest.submit().get();
                } catch (Exception e) {
                    // F-027: a Subsonic cover that is not at the player size (offline, or cache only,
                    // after the setting changed) may be in the disk cache at another size.
                    file = albumId.startsWith("ir_") ? null : cachedAtOtherSize(context, albumId);
                    if (file == null) throw e;
                }
            } catch (Exception e) {
                throw new FileNotFoundException("Failed to load image for " + uri + ": " + e.getMessage());
            }
        }

        if (file == null || !file.exists()) {
            throw new FileNotFoundException("Artwork file not found for: " + uri);
        }

        // The fetcher no longer lets a Subsonic error answer into Glide's cache (F-03), but a cache
        // filled before that may still hold one under the cover's key: never hand it over as an image.
        try {
            if (MediaAnswerCheck.refusalOf(file) != null) {
                throw new FileNotFoundException("Artwork is not an image for: " + uri);
            }
        } catch (IOException e) {
            if (e instanceof FileNotFoundException) throw (FileNotFoundException) e;
            throw new FileNotFoundException("Artwork file not readable for: " + uri);
        }

        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY);
    }

    /** The cover at the first other size found in Glide's disk cache; cache only, never the network. */
    @Nullable
    private static File cachedAtOtherSize(Context context, String coverArtId) {
        for (String url : CoverFallback.fallbackUrls(coverArtId, Preferences.getPlayerImageSize())) {
            try {
                return Glide.with(context)
                        .asFile()
                        .load(url)
                        .diskCacheStrategy(DiskCacheStrategy.DATA)
                        .onlyRetrieveFromCache(true)
                        .submit().get();
            } catch (Exception ignored) {
                // Not cached at this size: try the next.
            }
        }
        return null;
    }

    @Override
    public boolean onCreate() {
        return true;
    }

    @Nullable
    @Override
    public Cursor query(@NonNull Uri uri, @Nullable String[] strings, @Nullable String s, @Nullable String[] strings1, @Nullable String s1) {
        return null;
    }

    @Nullable
    @Override
    public String getType(@NonNull Uri uri) {
        return "";
    }

    @Nullable
    @Override
    public Uri insert(@NonNull Uri uri, @Nullable ContentValues contentValues) {
        return null;
    }

    @Override
    public int delete(@NonNull Uri uri, @Nullable String s, @Nullable String[] strings) {
        return 0;
    }

    @Override
    public int update(@NonNull Uri uri, @Nullable ContentValues contentValues, @Nullable String s, @Nullable String[] strings) {
        return 0;
    }
}
