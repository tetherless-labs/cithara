package com.gesaracino.cithara.subsonic.api.albumsonglist;

import com.gesaracino.cithara.subsonic.base.ApiResponse;

import java.util.Map;

import retrofit2.Call;
import retrofit2.http.GET;
import retrofit2.http.Headers;
import retrofit2.http.Query;
import retrofit2.http.QueryMap;

public interface AlbumSongListService {
    @GET("getAlbumList")
    Call<ApiResponse> getAlbumList(@QueryMap Map<String, String> params, @Query("type") String type, @Query("size") int size, @Query("offset") int offset);

    @GET("getAlbumList2")
    Call<ApiResponse> getAlbumList2(@QueryMap Map<String, String> params, @Query("type") String type, @Query("size") int size, @Query("offset") int offset, @Query("fromYear") Integer fromYear, @Query("toYear") Integer toYear, @Query("musicFolderId") String musicFolderId);

    @Headers("Cache-Control: no-cache")
    @GET("getAlbumList2")
    Call<ApiResponse> getAlbumList2ForSync(@QueryMap Map<String, String> params, @Query("type") String type, @Query("size") int size, @Query("offset") int offset, @Query("fromYear") Integer fromYear, @Query("toYear") Integer toYear, @Query("musicFolderId") String musicFolderId);

    @GET("getRandomSongs")
    Call<ApiResponse> getRandomSongs(@QueryMap Map<String, String> params, @Query("size") int size, @Query("fromYear") Integer fromYear, @Query("toYear") Integer toYear, @Query("musicFolderId") String musicFolderId);

    @Headers("Cache-Control: no-cache")
    @GET("getRandomSongs")
    Call<ApiResponse> getRandomSongsForRefresh(@QueryMap Map<String, String> params, @Query("size") int size, @Query("fromYear") Integer fromYear, @Query("toYear") Integer toYear, @Query("musicFolderId") String musicFolderId);

    @GET("getRandomSongs")
    Call<ApiResponse> getRandomSongs(@QueryMap Map<String, String> params, @Query("size") int size, @Query("fromYear") Integer fromYear, @Query("toYear") Integer toYear, @Query("genre") String genre, @Query("musicFolderId") String musicFolderId);

    @Headers("Cache-Control: no-cache")
    @GET("getRandomSongs")
    Call<ApiResponse> getRandomSongsForRefresh(@QueryMap Map<String, String> params, @Query("size") int size, @Query("fromYear") Integer fromYear, @Query("toYear") Integer toYear, @Query("genre") String genre, @Query("musicFolderId") String musicFolderId);

    @GET("getSongsByGenre")
    Call<ApiResponse> getSongsByGenre(@QueryMap Map<String, String> params, @Query("genre") String genre, @Query("count") int count, @Query("offset") int offset, @Query("musicFolderId") String musicFolderId);

    @Headers("Cache-Control: no-cache")
    @GET("getSongsByGenre")
    Call<ApiResponse> getSongsByGenreForRefresh(@QueryMap Map<String, String> params, @Query("genre") String genre, @Query("count") int count, @Query("offset") int offset, @Query("musicFolderId") String musicFolderId);

    @GET("getNowPlaying")
    Call<ApiResponse> getNowPlaying(@QueryMap Map<String, String> params);

    @GET("getStarred")
    Call<ApiResponse> getStarred(@QueryMap Map<String, String> params);

    @GET("getStarred2")
    Call<ApiResponse> getStarred2(@QueryMap Map<String, String> params);

    @Headers("Cache-Control: no-cache")
    @GET("getStarred2")
    Call<ApiResponse> getStarred2ForSync(@QueryMap Map<String, String> params);
}
