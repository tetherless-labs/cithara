package com.gesaracino.cithara.subsonic.api.bookmarks;

import com.gesaracino.cithara.subsonic.base.ApiResponse;

import java.util.List;
import java.util.Map;

import retrofit2.Call;
import retrofit2.http.Field;
import retrofit2.http.FieldMap;
import retrofit2.http.FormUrlEncoded;
import retrofit2.http.GET;
import retrofit2.http.POST;
import retrofit2.http.Query;
import retrofit2.http.QueryMap;

public interface BookmarksService {
    // Never from the HTTP cache: offline, a stale saved queue must not answer in place of the offline text.
    @retrofit2.http.Headers("Cache-Control: no-cache, no-store")
    @GET("getPlayQueue")
    Call<ApiResponse> getPlayQueue(@QueryMap Map<String, String> params);

    @GET("savePlayQueue")
    Call<ApiResponse> savePlayQueue(@QueryMap Map<String, String> params, @Query("id") List<String> ids, @Query("current") String current, @Query("position") long position);

    /**
     * The form-POST variant of {@link #savePlayQueue}, for a server that declares formPost: the same
     * path and parameters, all of them in the body, so a long queue does not make a long URL and
     * the credentials are not in the URL. Each song is one repeated {@code id} field, in order. See
     * {@code WriteTransport}.
     */
    @FormUrlEncoded
    @POST("savePlayQueue")
    Call<ApiResponse> savePlayQueueForm(@FieldMap Map<String, String> params, @Field("id") List<String> ids, @Field("current") String current, @Field("position") long position);

    @retrofit2.http.Headers("Cache-Control: no-cache, no-store")
    @GET("getBookmarks")
    Call<ApiResponse> getBookmarks(@QueryMap Map<String, String> params);

    @GET("createBookmark")
    Call<ApiResponse> createBookmark(@QueryMap Map<String, String> params, @Query("id") String id, @Query("position") long position);

    @GET("deleteBookmark")
    Call<ApiResponse> deleteBookmark(@QueryMap Map<String, String> params, @Query("id") String id);
}
