package com.gesaracino.cithara.subsonic.api.system;

import com.gesaracino.cithara.core.network.ProbeDeadline;
import com.gesaracino.cithara.core.network.ReachabilityProbe;
import com.gesaracino.cithara.subsonic.base.ApiResponse;

import java.util.Map;

import retrofit2.Call;
import retrofit2.http.GET;
import retrofit2.http.Headers;
import retrofit2.http.QueryMap;
import retrofit2.http.Tag;

public interface SystemService {
    /** A live check: the HTTP cache neither answers nor keeps it. */
    @Headers("Cache-Control: no-cache, no-store")
    @GET("ping")
    Call<ApiResponse> ping(@QueryMap Map<String, String> params, @Tag ReachabilityProbe probe,
                           @Tag ProbeDeadline deadline);

    @GET("getLicense")
    Call<ApiResponse> getLicense(@QueryMap Map<String, String> params);

    @GET("getOpenSubsonicExtensions")
    Call<ApiResponse> getOpenSubsonicExtensions(@QueryMap Map<String, String> params);
}
