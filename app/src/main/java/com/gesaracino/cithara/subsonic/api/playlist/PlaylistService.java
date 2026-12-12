package com.gesaracino.cithara.subsonic.api.playlist;

import com.gesaracino.cithara.subsonic.base.ApiResponse;

import java.util.ArrayList;
import java.util.Map;

import retrofit2.Call;
import retrofit2.http.Field;
import retrofit2.http.FieldMap;
import retrofit2.http.FormUrlEncoded;
import retrofit2.http.GET;
import retrofit2.http.Headers;
import retrofit2.http.POST;
import retrofit2.http.Query;
import retrofit2.http.QueryMap;

public interface PlaylistService {
    @GET("getPlaylists")
    Call<ApiResponse> getPlaylists(@QueryMap Map<String, String> params);

    /** Sync read revalidates cached catalogue data so a forced refresh reaches the server. */
    @Headers("Cache-Control: no-cache")
    @GET("getPlaylists")
    Call<ApiResponse> getPlaylistsForSync(@QueryMap Map<String, String> params);

    @Headers("Cache-Control: no-store")
    @GET("getPlaylists")
    Call<ApiResponse> getPlaylistsFresh(@QueryMap Map<String, String> params);

    @GET("getPlaylist")
    Call<ApiResponse> getPlaylist(@QueryMap Map<String, String> params, @Query("id") String id);

    /** User-initiated detail refresh bypasses the HTTP cache. */
    @Headers("Cache-Control: no-cache")
    @GET("getPlaylist")
    Call<ApiResponse> getPlaylistForRefresh(@QueryMap Map<String, String> params, @Query("id") String id);

    @Headers("Cache-Control: no-store")
    @GET("getPlaylist")
    Call<ApiResponse> getPlaylistFresh(@QueryMap Map<String, String> params, @Query("id") String id);

    @GET("createPlaylist")
    Call<ApiResponse> createPlaylist(@QueryMap Map<String, String> params, @Query("playlistId") String playlistId, @Query("name") String name, @Query("songId") ArrayList<String> songsId);

    /**
     * isPublic is boxed so a caller can decline to set a visibility at all. Retrofit leaves a query
     * parameter out of the request when its value is null, and a primitive can never be null, which
     * is why public used to go out on every call.
     */
    @GET("updatePlaylist")
    Call<ApiResponse> updatePlaylist(@QueryMap Map<String, String> params, @Query("playlistId") String playlistId, @Query("name") String name, @Query("public") Boolean isPublic, @Query("songIdToAdd") ArrayList<String> songIdToAdd, @Query("songIndexToRemove") ArrayList<Integer> songIndexToRemove);

    /**
     * The form-POST variant of {@link #createPlaylist}, for a server that declares formPost: the same
     * path and parameters, all of them in the body, so a long list of songs does not make a long
     * URL and the credentials are not in the URL. Each song is one repeated {@code songId} field,
     * in order. See {@code WriteTransport}.
     */
    @FormUrlEncoded
    @POST("createPlaylist")
    Call<ApiResponse> createPlaylistForm(@FieldMap Map<String, String> params, @Field("playlistId") String playlistId, @Field("name") String name, @Field("songId") ArrayList<String> songsId);

    /** The form-POST variant of {@link #updatePlaylist}; see {@link #createPlaylistForm}. */
    @FormUrlEncoded
    @POST("updatePlaylist")
    Call<ApiResponse> updatePlaylistForm(@FieldMap Map<String, String> params, @Field("playlistId") String playlistId, @Field("name") String name, @Field("public") Boolean isPublic, @Field("songIdToAdd") ArrayList<String> songIdToAdd, @Field("songIndexToRemove") ArrayList<Integer> songIndexToRemove);

    @GET("deletePlaylist")
    Call<ApiResponse> deletePlaylist(@QueryMap Map<String, String> params, @Query("id") String id);
}
