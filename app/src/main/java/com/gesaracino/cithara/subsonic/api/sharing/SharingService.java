package com.gesaracino.cithara.subsonic.api.sharing;

import com.gesaracino.cithara.subsonic.base.ApiResponse;

import java.util.Map;

import retrofit2.Call;
import retrofit2.http.GET;
import retrofit2.http.Headers;
import retrofit2.http.Query;
import retrofit2.http.QueryMap;

public interface SharingService {
    @GET("getShares")
    Call<ApiResponse> getShares(@QueryMap Map<String, String> params);

    /** The read of a screen that asks the server (a pull, a Retry, a read after a change): the cache keeps the answer. */
    @Headers("Cache-Control: no-cache")
    @GET("getShares")
    Call<ApiResponse> getSharesForRefresh(@QueryMap Map<String, String> params);

    /** Evidence for a waiting change: the cache neither answers nor keeps it. */
    @Headers("Cache-Control: no-store")
    @GET("getShares")
    Call<ApiResponse> getSharesFresh(@QueryMap Map<String, String> params);

    @Headers("Cache-Control: no-store")
    @GET("createShare")
    Call<ApiResponse> createShare(@QueryMap Map<String, String> params, @Query("id") String id, @Query("description") String description, @Query("expires") Long expires);

    @Headers("Cache-Control: no-store")
    @GET("updateShare")
    Call<ApiResponse> updateShare(@QueryMap Map<String, String> params, @Query("id") String id, @Query("description") String description, @Query("expires") Long expires);

    @Headers("Cache-Control: no-store")
    @GET("deleteShare")
    Call<ApiResponse> deleteShare(@QueryMap Map<String, String> params, @Query("id") String id);
}
