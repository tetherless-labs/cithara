package com.gesaracino.cithara.subsonic.api.bookmarks;

import android.util.Log;

import com.gesaracino.cithara.subsonic.RetrofitClient;
import com.gesaracino.cithara.subsonic.Subsonic;
import com.gesaracino.cithara.subsonic.base.ApiResponse;
import com.gesaracino.cithara.subsonic.protocol.WriteTransport;

import java.util.List;

import retrofit2.Call;

public class BookmarksClient {
    private static final String TAG = "BookmarksClient";

    private final Subsonic subsonic;
    private final BookmarksService bookmarksService;

    // Chooses, per call, between the GET and the form POST of savePlayQueue.
    private final WriteTransport writeTransport;

    public BookmarksClient(Subsonic subsonic) {
        this(subsonic, new WriteTransport());
    }

    /** For a test that fixes the transport instead of reading the active server's profile. */
    public BookmarksClient(Subsonic subsonic, WriteTransport writeTransport) {
        this.subsonic = subsonic;
        this.writeTransport = writeTransport;
        this.bookmarksService = new RetrofitClient(subsonic).getRetrofit().create(BookmarksService.class);
    }

    public Call<ApiResponse> getPlayQueue() {
        Log.d(TAG, "getPlayQueue()");
        return bookmarksService.getPlayQueue(subsonic.getParams());
    }

    public Call<ApiResponse> savePlayQueue(List<String> ids, String current, long position) {
        Log.d(TAG, "savePlayQueue()");
        return writeTransport.choose(
                () -> bookmarksService.savePlayQueueForm(subsonic.getParams(), ids, current, position),
                () -> bookmarksService.savePlayQueue(subsonic.getParams(), ids, current, position));
    }

    public Call<ApiResponse> getBookmarks() {
        Log.d(TAG, "getBookmarks()");
        return bookmarksService.getBookmarks(subsonic.getParams());
    }

    public Call<ApiResponse> createBookmark(String id, long positionMs) {
        Log.d(TAG, "createBookmark() id=" + id + " position=" + positionMs);
        return bookmarksService.createBookmark(subsonic.getParams(), id, positionMs);
    }

    public Call<ApiResponse> deleteBookmark(String id) {
        Log.d(TAG, "deleteBookmark() id=" + id);
        return bookmarksService.deleteBookmark(subsonic.getParams(), id);
    }
}
