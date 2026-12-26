package com.gesaracino.cithara.subsonic.api.browsing;

import com.gesaracino.cithara.subsonic.base.ApiResponse;

import java.util.Map;

import retrofit2.Call;
import retrofit2.http.GET;
import retrofit2.http.Headers;
import retrofit2.http.Query;
import retrofit2.http.QueryMap;

public interface BrowsingService {
    @GET("getMusicFolders")
    Call<ApiResponse> getMusicFolders(@QueryMap Map<String, String> params);

    @Headers("Cache-Control: no-cache")
    @GET("getMusicFolders")
    Call<ApiResponse> getMusicFoldersForRefresh(@QueryMap Map<String, String> params);

    @GET("getIndexes")
    Call<ApiResponse> getIndexes(@QueryMap Map<String, String> params, @Query("musicFolderId") String musicFolderId, @Query("ifModifiedSince") Long ifModifiedSince);

    @Headers("Cache-Control: no-cache")
    @GET("getIndexes")
    Call<ApiResponse> getIndexesForRefresh(@QueryMap Map<String, String> params, @Query("musicFolderId") String musicFolderId, @Query("ifModifiedSince") Long ifModifiedSince);

    @GET("getMusicDirectory")
    Call<ApiResponse> getMusicDirectory(@QueryMap Map<String, String> params, @Query("id") String id);

    @Headers("Cache-Control: no-cache")
    @GET("getMusicDirectory")
    Call<ApiResponse> getMusicDirectoryForRefresh(@QueryMap Map<String, String> params, @Query("id") String id);

    @GET("getGenres")
    Call<ApiResponse> getGenres(@QueryMap Map<String, String> params);

    /** Sync read revalidates cached catalogue data so a forced refresh reaches the server. */
    @Headers("Cache-Control: no-cache")
    @GET("getGenres")
    Call<ApiResponse> getGenresForSync(@QueryMap Map<String, String> params);

    @GET("getArtists")
    Call<ApiResponse> getArtists(@QueryMap Map<String, String> params, @Query("musicFolderId") String musicFolderId);

    @Headers("Cache-Control: no-cache")
    @GET("getArtists")
    Call<ApiResponse> getArtistsForSync(@QueryMap Map<String, String> params, @Query("musicFolderId") String musicFolderId);

    @GET("getArtist")
    Call<ApiResponse> getArtist(@QueryMap Map<String, String> params, @Query("id") String id);

    @Headers("Cache-Control: no-cache")
    @GET("getArtist")
    Call<ApiResponse> getArtistForSync(@QueryMap Map<String, String> params, @Query("id") String id);

    @GET("getAlbum")
    Call<ApiResponse> getAlbum(@QueryMap Map<String, String> params, @Query("id") String id);

    @Headers("Cache-Control: no-cache")
    @GET("getAlbum")
    Call<ApiResponse> getAlbumForSync(@QueryMap Map<String, String> params, @Query("id") String id);

    @GET("getSong")
    Call<ApiResponse> getSong(@QueryMap Map<String, String> params, @Query("id") String id);

    /** Playback reads must revalidate before updating saved favorite state. */
    @Headers("Cache-Control: no-cache, no-store")
    @GET("getSong")
    Call<ApiResponse> getSongForPlayback(@QueryMap Map<String, String> params, @Query("id") String id);

    @GET("getVideos")
    Call<ApiResponse> getVideos(@QueryMap Map<String, String> params);

    @GET("getVideoInfo")
    Call<ApiResponse> getVideoInfo(@QueryMap Map<String, String> params, @Query("id") String id);

    @GET("getArtistInfo")
    Call<ApiResponse> getArtistInfo(@QueryMap Map<String, String> params, @Query("id") String id);

    @GET("getArtistInfo2")
    Call<ApiResponse> getArtistInfo2(@QueryMap Map<String, String> params, @Query("id") String id);

    @Headers("Cache-Control: no-cache")
    @GET("getArtistInfo2")
    Call<ApiResponse> getArtistInfo2ForRefresh(@QueryMap Map<String, String> params, @Query("id") String id);

    @GET("getAlbumInfo")
    Call<ApiResponse> getAlbumInfo(@QueryMap Map<String, String> params, @Query("id") String id);

    @GET("getAlbumInfo2")
    Call<ApiResponse> getAlbumInfo2(@QueryMap Map<String, String> params, @Query("id") String id);

    @Headers("Cache-Control: no-cache")
    @GET("getAlbumInfo2")
    Call<ApiResponse> getAlbumInfo2ForRefresh(@QueryMap Map<String, String> params, @Query("id") String id);

    @GET("getSimilarSongs")
    Call<ApiResponse> getSimilarSongs(@QueryMap Map<String, String> params, @Query("id") String id, @Query("count") int count);

    @GET("getSimilarSongs2")
    Call<ApiResponse> getSimilarSongs2(@QueryMap Map<String, String> params, @Query("id") String id, @Query("count") int count);

    @GET("getTopSongs")
    Call<ApiResponse> getTopSongs(@QueryMap Map<String, String> params, @Query("artist") String artist, @Query("count") int count);

    @Headers("Cache-Control: no-cache")
    @GET("getTopSongs")
    Call<ApiResponse> getTopSongsForRefresh(@QueryMap Map<String, String> params, @Query("artist") String artist, @Query("count") int count);

    /** getTopSongs by artist id: the OpenSubsonic extension topSongsByArtistId (id takes precedence, artist is not required). */
    @GET("getTopSongs")
    Call<ApiResponse> getTopSongsByArtistId(@QueryMap Map<String, String> params, @Query("id") String artistId, @Query("count") int count);

    @Headers("Cache-Control: no-cache")
    @GET("getTopSongs")
    Call<ApiResponse> getTopSongsByArtistIdForRefresh(@QueryMap Map<String, String> params, @Query("id") String artistId, @Query("count") int count);
}
