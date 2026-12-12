package com.gesaracino.cithara.util

import android.content.Context
import com.gesaracino.cithara.core.network.NetworkGraph
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.exoplayer.drm.DrmSessionManagerProvider
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.ExtractorsFactory

@UnstableApi
class DynamicMediaSourceFactory(
    private val context: Context
) : MediaSource.Factory {

    override fun createMediaSource(mediaItem: MediaItem): MediaSource {
        // Detect radio streams in a backwards-compatible way.
        // Older app versions tagged radio items via MediaMetadata extras
        // (`type == MEDIA_TYPE_RADIO`), while newer versions use an
        // "ir-" mediaId prefix. Support BOTH so radio works after rebases.
        val mediaType = mediaItem.mediaMetadata.extras?.getString("type", "")
        val isRadio = mediaType == Constants.MEDIA_TYPE_RADIO || mediaItem.mediaId.startsWith("ir-")

        val streamingCacheSize = Preferences.getStreamingCacheSize()
        val bypassCache = isRadio

        val useUpstream = when {
            streamingCacheSize.toInt() == 0 -> true
            streamingCacheSize > 0 && bypassCache -> true
            streamingCacheSize > 0 && !bypassCache -> false
            else -> true
        }

        val dataSourceFactory: DataSource.Factory = if (bypassCache) {
            // For radio streams, use a DataSourceFactory with ICY metadata support
            DownloadUtil.getUpstreamDataSourceFactoryForRadio(context)
        } else if (useUpstream) {
            DownloadUtil.getUpstreamDataSourceFactory(context)
        } else {
            DownloadUtil.getCacheDataSourceFactory(context)
        }

        return when {
            mediaItem.localConfiguration?.mimeType == MimeTypes.APPLICATION_M3U8 ||
                    mediaItem.localConfiguration?.uri?.lastPathSegment?.endsWith(".m3u8", ignoreCase = true) == true -> {
                HlsMediaSource.Factory(dataSourceFactory).createMediaSource(mediaItem)
            }

            else -> {
                val uri = mediaItem.localConfiguration?.uri
                // A download (file or content address) is read as it is: never a request to a server, never a time offset.
                val isLocal = uri?.scheme == "file" || uri?.scheme == "content"
                val isTranscoding = !isLocal && uri?.getQueryParameter("format") != null && uri.getQueryParameter("format") != "raw"

                // A transcode the app asked for has a constant bitrate (the bitrate is part of the request), so once the
                // length is known (a download, a copy in the streaming cache, the server's own cache of it) containers
                // without a table, ADTS AAC for one, are sought by bytes in that data instead of through a stream from
                // the server. A transcode still being made has no length and stays unseekable by bytes.
                // With no network the address asks for the original, and what the streaming cache finds for it can be a
                // transcode that was cached on a network (OfflineStreamingCacheKeyFactory), so the same holds there.
                val containers: ExtractorsFactory = DefaultExtractorsFactory()
                    .setConstantBitrateSeekingEnabled(isTranscoding || (!isLocal && !isRadio && !hasNetwork()))

                // A reconnect resumes with a range request, which radio and the transcodes the app asks for do not support.
                val watched = !isRadio && !isTranscoding
                // What the server answers to this song's requests decides how it is sought (StreamSeekPolicy).
                val answers = if (isRadio || isLocal) null else StreamAnswers()
                // A container that reads as seekable while the server cannot start a stream at a byte (a chunked transcode
                // that answers a range with 416) is not: a song started at a saved position plays from the start.
                val extractorsFactory: ExtractorsFactory = if (answers != null) SeekGuardedExtractorsFactory(containers, answers) else containers
                val upstreamFactory = if (watched) StallDetectingDataSource.Factory(dataSourceFactory, mediaItem) else dataSourceFactory
                val loadingFactory = if (answers != null) AnswerProbingDataSource.Factory(upstreamFactory, answers) else upstreamFactory
                val progressiveFactory = ProgressiveMediaSource.Factory(loadingFactory, extractorsFactory)
                if (watched) progressiveFactory.setLoadErrorHandlingPolicy(StallDetectingDataSource.RetryPolicy())

                // A transcode the app asked for goes through TranscodingMediaSource whether or not the server declares
                // transcodeOffset: it also reopens a stream that came in chunked from the streaming cache once the cache holds it
                // whole, so the song can be sought with or without a network.
                if (isTranscoding) {
                     TranscodingMediaSource(
                         mediaItem,
                         dataSourceFactory,
                         progressiveFactory,
                         answers,
                         offsetDeclared = { OpenSubsonicExtensionsUtil.isTranscodeOffsetExtensionAvailable() },
                         hasNetwork = { hasNetwork() },
                         heldWhole = { StreamingCacheHolds.whole(DownloadUtil.getStreamingCacheForPreload(context), uri) },
                     )
                } else {
                     MetadataDurationMediaSource(progressiveFactory.createMediaSource(mediaItem), answers)
                }
            }
        }
    }

    /**
     * The device has a network, as [DownloadUtil] asks for the streaming cache's keys: only "no usable network" (the
     * connectivity snapshot is null) is offline. Offline a `timeOffset` request is never made (it would miss the cache and
     * fail); what is in the cache or on the device is sought by bytes. If the snapshot cannot be read the device counts as
     * connected, as before.
     */
    internal fun hasNetwork(): Boolean = try {
        NetworkGraph.connectivitySnapshot() != null
    } catch (exception: RuntimeException) {
        true
    }

    override fun setDrmSessionManagerProvider(drmSessionManagerProvider: DrmSessionManagerProvider): MediaSource.Factory {
        TODO("Not yet implemented")
    }

    override fun setLoadErrorHandlingPolicy(loadErrorHandlingPolicy: LoadErrorHandlingPolicy): MediaSource.Factory {
        TODO("Not yet implemented")
    }

    override fun getSupportedTypes(): IntArray {
        return intArrayOf(
            C.CONTENT_TYPE_HLS,
            C.CONTENT_TYPE_OTHER
        )
    }
}
