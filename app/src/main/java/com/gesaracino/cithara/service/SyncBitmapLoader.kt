package com.gesaracino.cithara.service

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.Base64
import android.util.Log
import android.util.LruCache
import androidx.media3.common.util.BitmapLoader
import androidx.media3.common.util.UnstableApi
import com.bumptech.glide.Glide
import com.bumptech.glide.signature.ObjectKey
import com.gesaracino.cithara.glide.CoverFallback
import com.gesaracino.cithara.glide.CustomGlideRequest
import com.gesaracino.cithara.provider.AlbumArtContentProvider
import com.gesaracino.cithara.util.MediaLogLabel
import com.gesaracino.cithara.util.Preferences
import com.gesaracino.cithara.util.RadioCoverArtDownloader
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.SettableFuture
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException

// Custom BitmapLoader that returns immediateFuture on cache hits. Works around
// Media3 MediaSessionLegacyStub pushing an initial setMetadata(bitmap=null) to
// the legacy AVRCP bridge whenever loadBitmapFromMetadata returns a non-done
// future — Tesla's Bluetooth stack latches on that null-bitmap push and then
// ignores the later bitmap arrival when the new bitmap is pixel-identical to
// the previous track's (same-album tracks on issue #470).
@UnstableApi
class SyncBitmapLoader(
    private val context: Context
) : BitmapLoader {

    private val cache = LruCache<Uri, Bitmap>(CACHE_SIZE)
    private val prewarmingUris = ConcurrentHashMap.newKeySet<Uri>()
    private val executor: ExecutorService = Executors.newFixedThreadPool(2)

    override fun supportsMimeType(mimeType: String): Boolean {
        return mimeType.startsWith("image/")
    }

    override fun decodeBitmap(data: ByteArray): ListenableFuture<Bitmap> {
        return try {
            val bitmap = BitmapFactory.decodeByteArray(data, 0, data.size)
                ?: return Futures.immediateFailedFuture(
                    IOException("BitmapFactory returned null for ${data.size}B")
                )
            Futures.immediateFuture(bitmap)
        } catch (e: Exception) {
            Log.w(TAG, "decodeBitmap failed", e)
            Futures.immediateFailedFuture(e)
        }
    }

    private fun resolveModel(uri: Uri): Any {
        if (uri.authority == AlbumArtContentProvider.AUTHORITY &&
            uri.pathSegments.firstOrNull() == AlbumArtContentProvider.ALBUM_ART
        ) {
            val albumId = uri.lastPathSegment
            if (albumId != null) {
                if (albumId.startsWith("rl_")) {
                    val localFile = RadioCoverArtDownloader.getLocalCoverFile(albumId.substring("rl_".length))
                    if (localFile != null && localFile.exists()) {
                        return localFile
                    }
                } else if (albumId.startsWith("ir_")) {
                    val encodedUrl = albumId.substring("ir_".length)
                    val decodedUrl = String(Base64.decode(encodedUrl, Base64.URL_SAFE or Base64.NO_WRAP))
                    return decodedUrl
                } else {
                    return CustomGlideRequest.createUrl(albumId, Preferences.getPlayerImageSize())
                }
            }
        }
        return uri
    }

    private fun fetchBitmap(model: Any, cacheOnly: Boolean = false): Bitmap {
        var request = Glide.with(context)
            .asBitmap()
            .load(model)

        if (model is File) {
            request = request.signature(ObjectKey(model.lastModified()))
        }

        if ((cacheOnly || Preferences.isDataSavingMode()) && model is String) {
            request = request.onlyRetrieveFromCache(true)
        }

        return request.submit(MAX_ART_SIZE, MAX_ART_SIZE).get()
    }

    /**
     * The artwork of [uri]; when a Subsonic cover cannot be loaded at the player size (offline, or
     * cache only, after the setting changed) the same cover at another size from the disk cache
     * (F-027), which never adds network traffic.
     */
    private fun fetchBitmapWithFallback(uri: Uri): Bitmap {
        val model = resolveModel(uri)
        try {
            return fetchBitmap(model)
        } catch (e: Exception) {
            val albumId = uri.lastPathSegment
            val isCover = model is String && uri.authority == AlbumArtContentProvider.AUTHORITY &&
                albumId != null && !albumId.startsWith("rl_") && !albumId.startsWith("ir_")
            if (!isCover) throw e
            for (url in CoverFallback.fallbackUrls(albumId!!, Preferences.getPlayerImageSize())) {
                try {
                    return fetchBitmap(url, cacheOnly = true)
                } catch (_: Exception) {
                }
            }
            throw e
        }
    }

    override fun loadBitmap(uri: Uri): ListenableFuture<Bitmap> {
        cache.get(uri)?.let {
            return Futures.immediateFuture(it)
        }
        val future = SettableFuture.create<Bitmap>()
        executor.execute {
            try {
                val bitmap = fetchBitmapWithFallback(uri)
                cache.put(uri, bitmap)
                future.set(bitmap)
            } catch (e: Exception) {
                future.setException(e)
            }
        }
        return future
    }

    fun prewarm(uri: Uri) {
        if (cache.get(uri) != null || !prewarmingUris.add(uri)) return
        try {
            executor.execute {
                try {
                    if (cache.get(uri) != null) return@execute
                    val bitmap = fetchBitmapWithFallback(uri)
                    cache.put(uri, bitmap)
                } catch (_: Exception) {
                } finally {
                    prewarmingUris.remove(uri)
                }
            }
        } catch (e: RejectedExecutionException) {
            prewarmingUris.remove(uri)
            // The artwork address can be a cover address with credentials: the log gets the class only.
            Log.w(TAG, "Unable to schedule artwork prewarm: ${MediaLogLabel.failure(e)}")
        }
    }

    fun shutdown() {
        executor.shutdown()
    }

    companion object {
        private const val TAG = "SyncBitmapLoader"
        private const val CACHE_SIZE = 20
        // Cap decode dimensions: album art over AVRCP only needs a modest cover
        // image, and bounding this keeps the LRU cache's worst-case heap small.
        private const val MAX_ART_SIZE = 512
    }
}
