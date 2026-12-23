package com.gesaracino.cithara.cast

import android.content.ContentResolver
import android.net.Uri
import android.os.Bundle
import androidx.media3.cast.DefaultMediaItemConverter
import androidx.media3.cast.MediaItemConverter
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.util.UnstableApi
import com.gesaracino.cithara.glide.CustomGlideRequest
import com.gesaracino.cithara.library.server.SignedInAccount
import com.gesaracino.cithara.service.HandOverName
import com.gesaracino.cithara.util.Constants
import com.gesaracino.cithara.util.Preferences
import com.google.android.gms.cast.MediaInfo
import com.google.android.gms.cast.MediaQueueItem
import org.json.JSONArray
import org.json.JSONObject
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Cast receivers fetch artwork by URL over the network, but the app's media items carry a
 * content:// artwork URI served in-process by AlbumArtContentProvider, which a separate Chromecast
 * device cannot reach (issue #115). Rewrite that to the server's http(s) cover-art URL before the
 * default conversion, so the receiver can load it.
 *
 * The content id also names the hand-over that sent the item ([HandOverName]: its tag, else [currentHandOver]), before
 * the media id: a receiver repeats the content id with the item, so the service knows an item of an earlier queue. The
 * receiver loads the separate content URL.
 *
 * Media3 gives back the app's own item only while it still holds it by content id; otherwise it converts what the
 * receiver sends, without the extras that playback is recorded from. So the custom data also says what the item is:
 * its type and duration, with a check code (HMAC-SHA256, its first half) over them, the content id, and the server
 * address and user name in use, keyed with the active server entry's local random id. Only the code is sent of those
 * three. The extras are restored only when the code matches what is in use now.
 */
@UnstableApi
class CastMediaItemConverter(private val currentHandOver: () -> HandOverName? = { null }) : MediaItemConverter {

    private val delegate = DefaultMediaItemConverter()

    override fun toMediaQueueItem(mediaItem: MediaItem): MediaQueueItem {
        val item = withRemoteArtwork(mediaItem)
        val name = item.localConfiguration?.tag as? HandOverName ?: currentHandOver()
        if (name == null || item.mediaId == MediaItem.DEFAULT_MEDIA_ID) return delegate.toMediaQueueItem(item)
        val contentId = PREFIX + name.value + SEPARATOR + item.mediaId
        val queueItem = delegate.toMediaQueueItem(item.buildUpon().setMediaId(contentId).build())
        val media = queueItem.media ?: return queueItem
        val customData = media.customData?.let { JSONObject(it.toString()) } ?: JSONObject()
        // The default converter also copies the media id into the custom data: that copy stays the media id.
        customData.optJSONObject("mediaItem")?.put("mediaId", item.mediaId)
        description(contentId, item.mediaMetadata.extras)?.let { customData.put(DESCRIPTION, it) }
        // A new item with that custom data, through the documented builders and getters.
        val info = MediaInfo.Builder(media.contentId).setContentType(media.contentType)
            .setMetadata(media.metadata).setCustomData(customData)
        media.contentUrl?.let(info::setContentUrl)
        if (media.streamType != MediaInfo.STREAM_TYPE_INVALID) info.setStreamType(media.streamType)
        return MediaQueueItem.Builder(info.build()).build()
    }

    override fun toMediaItem(mediaQueueItem: MediaQueueItem): MediaItem {
        val item = delegate.toMediaItem(mediaQueueItem)
        // An item from another app, or from an older version of this one, has no name.
        val media = mediaQueueItem.media ?: return item
        val named = media.contentId.takeIf { it.startsWith(PREFIX) }?.removePrefix(PREFIX) ?: return item
        val name = named.substringBefore(SEPARATOR, "")
        if (name.isEmpty()) return item
        val mediaId = named.substringAfter(SEPARATOR)
        val extras = extras(media, mediaId, item.mediaMetadata)
        // Verified extras are for the account in use, which the code was checked with.
        val restored = item.buildUpon().setMediaId(mediaId)
            .setTag(HandOverName(name, extras?.let { SignedInAccount.current() }))
        extras?.let {
            restored.setMediaMetadata(item.mediaMetadata.buildUpon().setExtras(it).build())
        }
        return restored.build()
    }

    /** The custom data entry that says what an item is: null for an item with no type, or with no active server. */
    private fun description(contentId: String, extras: Bundle?): JSONObject? {
        val type = extras?.getString("type") ?: return null
        val duration = extras.getInt("duration")
        val check = check(contentId, type, duration) ?: return null
        return JSONObject().put("type", type).put("duration", duration).put("check", check)
    }

    /**
     * The extras of an item sent for the server and account in use: null when the description is missing, altered or
     * for another one. The names and the cover are what the receiver repeats anyway; screens and history read them
     * here. It may repeat no artist and no album.
     */
    private fun extras(media: MediaInfo, mediaId: String, metadata: MediaMetadata): Bundle? {
        val description = media.customData?.optJSONObject(DESCRIPTION) ?: return null
        val type = description.opt("type") as? String ?: return null
        val duration = description.opt("duration") as? Int ?: return null
        val check = check(media.contentId, type, duration) ?: return null
        if (description.opt("check") != check) return null
        return Bundle().apply {
            putString("id", mediaId)
            putString("type", type)
            putInt("duration", duration)
            putString("title", metadata.title?.toString())
            putString("artist", metadata.artist?.toString())
            putString("album", metadata.albumTitle?.toString())
            putString("coverArtId", coverArtId(metadata.artworkUri))
            if (type == Constants.MEDIA_TYPE_RADIO) {
                // A station's name is its title, or its artist line once the stream has named a song.
                putString("stationName", (metadata.artist ?: metadata.title)?.toString())
            }
        }
    }

    private fun check(contentId: String, type: String, duration: Int): String? {
        val account = SignedInAccount.current() ?: return null
        val mac = Mac.getInstance(MAC).apply { init(SecretKeySpec(account.server.toByteArray(), MAC)) }
        val checked = JSONArray().put(contentId).put(type).put(duration).put(account.address).put(account.user).toString()
        return mac.doFinal(checked.toByteArray()).take(CHECK_BYTES).joinToString("") { "%02x".format(it) }
    }

    /** The cover art id of an artwork address as [withRemoteArtwork] sends it. A station's local cover has none. */
    private fun coverArtId(artwork: Uri?): String? = when {
        artwork == null -> null
        artwork.scheme == ContentResolver.SCHEME_CONTENT -> artwork.lastPathSegment?.takeUnless { it.startsWith("rl_") }
        artwork.lastPathSegment == "getCoverArt" -> artwork.getQueryParameter("id")
        else -> null
    }

    private fun withRemoteArtwork(item: MediaItem): MediaItem {
        val artwork = item.mediaMetadata.artworkUri ?: return item
        if (artwork.scheme != ContentResolver.SCHEME_CONTENT) return item

        // content://.../albumArt/<id> — the last segment is the cover-art id. Radio covers (rl_/ir_)
        // aren't server cover ids (local file / arbitrary URL), so leave those untouched.
        val coverArtId = artwork.lastPathSegment ?: return item
        if (coverArtId.startsWith("rl_") || coverArtId.startsWith("ir_")) return item

        val httpUrl = Uri.parse(CustomGlideRequest.createUrl(coverArtId, Preferences.getPlayerImageSize()))
        return item.buildUpon()
            .setMediaMetadata(item.mediaMetadata.buildUpon().setArtworkUri(httpUrl).build())
            .build()
    }

    private companion object {
        const val PREFIX = "cithara:"
        const val SEPARATOR = "/" // never part of a hand-over name, so the media id may hold it
        const val DESCRIPTION = "cithara" // the app's own entry in the custom data
        const val MAC = "HmacSHA256"
        const val CHECK_BYTES = 16 // half of the output, the least RFC 2104 asks for
    }
}
