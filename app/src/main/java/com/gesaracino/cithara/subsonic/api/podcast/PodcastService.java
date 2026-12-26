package com.gesaracino.cithara.subsonic.api.podcast;

import com.gesaracino.cithara.subsonic.base.ApiResponse;

import java.util.Map;

import retrofit2.Call;
import retrofit2.http.GET;
import retrofit2.http.Headers;
import retrofit2.http.Query;
import retrofit2.http.QueryMap;

public interface PodcastService {
    @GET("getPodcasts")
    Call<ApiResponse> getPodcasts(@QueryMap Map<String, String> params, @Query("includeEpisodes") boolean includeEpisodes, @Query("id") String id);

    /** The read of a screen that asks the server (a pull, a Retry, a read after a change): the cache keeps the answer. */
    @Headers("Cache-Control: no-cache")
    @GET("getPodcasts")
    Call<ApiResponse> getPodcastsForRefresh(@QueryMap Map<String, String> params, @Query("includeEpisodes") boolean includeEpisodes, @Query("id") String id);

    /** Evidence for a waiting change: the cache neither answers nor keeps it. */
    @Headers("Cache-Control: no-store")
    @GET("getPodcasts")
    Call<ApiResponse> getPodcastsFresh(@QueryMap Map<String, String> params, @Query("includeEpisodes") boolean includeEpisodes, @Query("id") String id);

    @GET("getNewestPodcasts")
    Call<ApiResponse> getNewestPodcasts(@QueryMap Map<String, String> params, @Query("count") int count);

    @Headers("Cache-Control: no-cache")
    @GET("getNewestPodcasts")
    Call<ApiResponse> getNewestPodcastsForRefresh(@QueryMap Map<String, String> params, @Query("count") int count);

    @GET("refreshPodcasts")
    Call<ApiResponse> refreshPodcasts(@QueryMap Map<String, String> params);

    @GET("createPodcastChannel")
    Call<ApiResponse> createPodcastChannel(@QueryMap Map<String, String> params, @Query("url") String url);

    @GET("deletePodcastChannel")
    Call<ApiResponse> deletePodcastChannel(@QueryMap Map<String, String> params, @Query("id") String id);

    @GET("deletePodcastEpisode")
    Call<ApiResponse> deletePodcastEpisode(@QueryMap Map<String, String> params, @Query("id") String id);

    /** A command: a stored answer would report a download that was never asked for. */
    @Headers("Cache-Control: no-cache, no-store")
    @GET("downloadPodcastEpisode")
    Call<ApiResponse> downloadPodcastEpisode(@QueryMap Map<String, String> params, @Query("id") String id);
}
