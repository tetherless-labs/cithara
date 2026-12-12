package com.gesaracino.cithara.subsonic.api.system;

import android.util.Log;

import com.gesaracino.cithara.core.network.ProbeDeadline;
import com.gesaracino.cithara.core.network.ProbeProfile;
import com.gesaracino.cithara.core.network.ReachabilityProbe;
import com.gesaracino.cithara.subsonic.RetrofitClient;
import com.gesaracino.cithara.subsonic.Subsonic;
import com.gesaracino.cithara.subsonic.base.ApiResponse;
import com.gesaracino.cithara.util.Preferences;

import java.util.concurrent.TimeUnit;

import retrofit2.Call;

public class SystemClient {
    private static final String TAG = "SystemClient";

    private final Subsonic subsonic;
    private final SystemService systemService;

    public SystemClient(Subsonic subsonic) {
        this.subsonic = subsonic;
        this.systemService = new RetrofitClient(subsonic).getRetrofit().create(SystemService.class);
    }

    public Call<ApiResponse> ping() {
        return ping(ProbeProfile.BACKGROUND);
    }

    /**
     * The ping. {@code profile} sets how long it waits (see {@link ProbeProfile}); the wait is a
     * connect and a read timeout, so its expiry is recorded as the probe's own failure.
     */
    public Call<ApiResponse> ping(ProbeProfile profile) {
        Log.d(TAG, "ping()");
        long timeoutMillis = profile.timeoutMillis(Preferences.getNetworkPingTimeout());
        // Tagged so the interceptor records this request's own failure, a timeout included.
        Call<ApiResponse> pingCall = systemService.ping(
                subsonic.getParams(),
                ReachabilityProbe.INSTANCE,
                new ProbeDeadline(timeoutMillis));
        // Only an outer bound: the connect and read timeouts above are what end a probe.
        pingCall.timeout().timeout(ProbeProfile.Companion.outerBoundMillis(timeoutMillis), TimeUnit.MILLISECONDS);
        return pingCall;
    }

    public Call<ApiResponse> getLicense() {
        Log.d(TAG, "getLicense()");
        return systemService.getLicense(subsonic.getParams());
    }

    public Call<ApiResponse> getOpenSubsonicExtensions() {
        Log.d(TAG, "getOpenSubsonicExtensions()");
        return systemService.getOpenSubsonicExtensions(subsonic.getParams());
    }
}
