package com.gesaracino.cithara.subsonic.api.medialibraryscanning;

import com.gesaracino.cithara.subsonic.base.ApiResponse;

import java.util.Map;

import retrofit2.Call;
import retrofit2.http.GET;
import retrofit2.http.QueryMap;

public interface MediaLibraryScanningService {
    // Never from the HTTP cache: a cached answer would report a scan that was never sent.
    @retrofit2.http.Headers("Cache-Control: no-cache, no-store")
    @GET("startScan")
    Call<ApiResponse> startScan(@QueryMap Map<String, String> params);

    // Same for the status: a cached "scanning" must not show while offline (it is polled while a scan runs).
    @retrofit2.http.Headers("Cache-Control: no-cache, no-store")
    @GET("getScanStatus")
    Call<ApiResponse> getScanStatus(@QueryMap Map<String, String> params);
}
