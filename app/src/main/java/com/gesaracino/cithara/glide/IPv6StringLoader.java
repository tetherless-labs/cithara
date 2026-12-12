package com.gesaracino.cithara.glide;

import android.net.Uri;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.bumptech.glide.Priority;
import com.bumptech.glide.load.DataSource;
import com.bumptech.glide.load.Key;
import com.bumptech.glide.load.Options;
import com.bumptech.glide.load.data.DataFetcher;
import com.bumptech.glide.load.model.ModelLoader;
import com.bumptech.glide.load.model.ModelLoaderFactory;
import com.bumptech.glide.load.model.MultiModelLoaderFactory;
import com.bumptech.glide.signature.ObjectKey;
import com.gesaracino.cithara.App;
import com.gesaracino.cithara.subsonic.media.MediaAnswerCheck;
import com.gesaracino.cithara.util.ClientCertManager;
import com.gesaracino.cithara.util.Preferences;
import com.gesaracino.cithara.util.ServerHeaders;

import java.io.IOException;
import java.io.InputStream;
import java.util.concurrent.TimeUnit;

import okhttp3.Call;
import okhttp3.OkHttpClient;
import com.gesaracino.cithara.diagnostics.ServerLogInterceptor;

import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;
import okio.BufferedSource;

public class IPv6StringLoader implements ModelLoader<String, InputStream> {
    private static final int DEFAULT_TIMEOUT_MS = 2500;
    private final OkHttpClient client;

    private IPv6StringLoader(OkHttpClient client) {
        this.client = client;
    }

    @Override
    public boolean handles(@NonNull String model) {
        return model.startsWith("http://") || model.startsWith("https://");
    }

    @Override
    public LoadData<InputStream> buildLoadData(@NonNull String model, int width, int height, @NonNull Options options) {
        if (!handles(model)) {
            return null;
        }
        return new LoadData<>(sourceKey(model), new IPv6StreamFetcher(client, model));
    }

    /**
     * Disk-cache source key: the credential- and address-independent cover art key when the
     * model is one of our cover art URLs, otherwise the URL itself. The fetcher still gets the
     * full URL, so the request keeps the server address and the current auth.
     */
    @NonNull
    private static Key sourceKey(@NonNull String model) {
        String stable = null;
        try {
            stable = CoverArtCacheKey.coverArtCacheKey(
                    model,
                    Preferences.getServerId(),
                    App.getSubsonicClientInstance(false).getUrl());
        } catch (RuntimeException e) {
            // no session or preferences not available: keep the URL-based key
        }
        return sourceKey(model, stable);
    }

    @NonNull
    static Key sourceKey(@NonNull String model, @Nullable String stableKey) {
        return new ObjectKey(stableKey != null ? stableKey : model);
    }

    private static class IPv6StreamFetcher implements DataFetcher<InputStream> {
        private final OkHttpClient client;
        private final String model;
        private Call call;
        private Response response;

        IPv6StreamFetcher(OkHttpClient client, String model) {
            this.client = client;
            this.model = model;
        }

        @Override
        public void loadData(@NonNull Priority priority, @NonNull DataCallback<? super InputStream> callback) {
            try {
                call = client.newCall(new Request.Builder().url(model).build());
                response = call.execute();
                if (!response.isSuccessful()) {
                    callback.onLoadFailed(new IOException("Request failed with status code: " + response.code()));
                    return;
                }

                ResponseBody body = response.body();
                if (body == null) {
                    callback.onLoadFailed(new IOException("Image response has no body"));
                    return;
                }

                // Some servers answer a missing cover with HTTP 200 and a Subsonic error (F-03). Taken as
                // the cover it would go into Glide's disk cache under the cover's key and stay there;
                // a failed load shows the placeholder and asks the server again next time.
                BufferedSource source = body.source();
                source.request(MediaAnswerCheck.HEAD_SIZE);
                byte[] head = source.peek().readByteArray(Math.min(MediaAnswerCheck.HEAD_SIZE, source.getBuffer().size()));
                MediaAnswerCheck.Refusal refusal = MediaAnswerCheck.refusalOf(response.header("Content-Type"), head);
                if (refusal != null) {
                    callback.onLoadFailed(new IOException(refusal.getMessage()));
                    return;
                }
                callback.onDataReady(body.byteStream());
            } catch (IOException | IllegalArgumentException e) {
                callback.onLoadFailed(e);
            }
        }

        @Override
        public void cleanup() {
            if (response != null) {
                response.close();
            }
        }

        @Override
        public void cancel() {
            if (call != null) {
                call.cancel();
            }
        }

        @NonNull
        @Override
        public Class<InputStream> getDataClass() {
            return InputStream.class;
        }

        @NonNull
        @Override
        public DataSource getDataSource() {
            return DataSource.REMOTE;
        }
    }

    private static OkHttpClient buildClient() {
        OkHttpClient.Builder builder = new OkHttpClient.Builder()
                .connectTimeout(DEFAULT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
                .readTimeout(DEFAULT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
                .addInterceptor(new ServerLogInterceptor())
                .addNetworkInterceptor(ServerHeaders.createInterceptor());
        if (ClientCertManager.INSTANCE.getSslSocketFactory() != null) {
            builder.sslSocketFactory(ClientCertManager.INSTANCE.getSslSocketFactory(),
                    ClientCertManager.INSTANCE.getTrustManager());
        }
        return builder.build();
    }

    public static class Factory implements ModelLoaderFactory<String, InputStream> {
        private final OkHttpClient client;

        public Factory() {
            client = buildClient();
        }

        @NonNull
        @Override
        public ModelLoader<String, InputStream> build(@NonNull MultiModelLoaderFactory multiFactory) {
            return new IPv6StringLoader(client);
        }

        @Override
        public void teardown() {
            // No-op
        }
    }

    /** Loads http(s) {@link Uri} models with the same client as {@link String} models. */
    public static class UriFactory implements ModelLoaderFactory<Uri, InputStream> {
        private final OkHttpClient client;

        public UriFactory() {
            client = buildClient();
        }

        @NonNull
        @Override
        public ModelLoader<Uri, InputStream> build(@NonNull MultiModelLoaderFactory multiFactory) {
            IPv6StringLoader stringLoader = new IPv6StringLoader(client);
            return new ModelLoader<Uri, InputStream>() {
                @Override
                public LoadData<InputStream> buildLoadData(@NonNull Uri model, int width, int height, @NonNull Options options) {
                    return stringLoader.buildLoadData(model.toString(), width, height, options);
                }

                @Override
                public boolean handles(@NonNull Uri model) {
                    return stringLoader.handles(model.toString());
                }
            };
        }

        @Override
        public void teardown() {
            // No-op
        }
    }
}
