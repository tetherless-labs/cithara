package com.gesaracino.cithara.util

import android.net.Uri
import android.util.Log
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.ContentMetadata

@UnstableApi
class StreamingCacheDataSource private constructor(
    private val cacheDataSource: CacheDataSource,
): DataSource {
    private val TAG = "StreamingCacheDataSource"

    private var currentDataSpec: DataSpec? = null

    class Factory(private val cacheDatasourceFactory: CacheDataSource.Factory): DataSource.Factory {
        override fun createDataSource(): DataSource {
            return StreamingCacheDataSource(cacheDatasourceFactory.createDataSource())
        }
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        return cacheDataSource.read(buffer, offset, length)
    }

    override fun addTransferListener(transferListener: TransferListener) {
        return cacheDataSource.addTransferListener(transferListener)
    }

    override fun open(dataSpec: DataSpec): Long {
        val ret = cacheDataSource.open(dataSpec)
        currentDataSpec = dataSpec
        return ret
    }

    override fun getUri(): Uri? {
        return cacheDataSource.uri
    }

    /**
     * The server's headers while the bytes come from the server, none while they come from the cache: what
     * [StreamSeekPolicy] reads of an answer (a length and no response is a stream held whole by the cache).
     * Without this the default, an empty map, hid every answer when the streaming cache is on.
     */
    override fun getResponseHeaders(): Map<String, List<String>> {
        return cacheDataSource.responseHeaders
    }

    override fun close() {
        cacheDataSource.close()

        val dataSpec = currentDataSpec

        if (dataSpec != null) {
            val cacheKey = cacheDataSource.cacheKeyFactory.buildCacheKey(dataSpec)
            val contentLength = ContentMetadata.getContentLength(cacheDataSource.cache.getContentMetadata(cacheKey));

            // The log names the song only, never the address or the key.
            if (contentLength == C.LENGTH_UNSET.toLong()) {
                Log.d(TAG, "Removing partial cache for ${MediaLogLabel.of(dataSpec.uri)}")
                cacheDataSource.cache.removeResource(cacheKey)
            } else {
                Log.d(TAG, "${MediaLogLabel.of(dataSpec.uri)} has been fully cached")
            }
        }
    }
}