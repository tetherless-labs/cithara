package com.gesaracino.cithara.service

import android.app.PendingIntent
import android.content.Context
import android.os.Bundle
import androidx.core.net.toUri
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaConstants
import androidx.media3.session.SessionError
import com.gesaracino.cithara.BuildConfig
import com.gesaracino.cithara.R
import com.gesaracino.cithara.util.ConstantsAA
import com.google.common.collect.ImmutableList

/** What [CarBrowseFallback] decides to show, built from the app's strings. */
@UnstableApi
class CarBrowseMessages(private val context: Context) {

    /**
     * The sign-in screen: Android Auto shows [message] with a button that opens the app. Legacy
     * browsers get it as a session error.
     */
    fun signIn(openAppIntent: PendingIntent): LibraryResult<ImmutableList<MediaItem>> {
        val extras = Bundle().apply {
            putString(
                MediaConstants.EXTRAS_KEY_ERROR_RESOLUTION_ACTION_LABEL_COMPAT,
                context.getString(R.string.aa_open_app_action)
            )
            putParcelable(MediaConstants.EXTRAS_KEY_ERROR_RESOLUTION_ACTION_INTENT_COMPAT, openAppIntent)
        }
        return LibraryResult.ofError(
            SessionError(
                SessionError.ERROR_SESSION_AUTHENTICATION_EXPIRED,
                context.getString(R.string.aa_sign_in_message),
                extras
            )
        )
    }

    /**
     * A one-item list: a browsable row that opens Downloads, the section that works without the
     * server. The row is titled like the Downloads section, because the car titles the page it opens
     * after the row that was tapped; the message is the heading above the row. [serverName] is null
     * when there is no network or no name.
     */
    fun messageRow(noNetwork: Boolean, serverName: String?): LibraryResult<ImmutableList<MediaItem>> {
        val title = context.getString(R.string.download_title_section)
        val subtitle = context.getString(R.string.aa_downloads_still_work)
        val extras = Bundle().apply {
            putString(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_GROUP_TITLE, serverTitle(noNetwork, serverName))
            putInt(
                MediaConstants.EXTRAS_KEY_CONTENT_STYLE_BROWSABLE,
                MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_LIST_ITEM
            )
            putInt(
                MediaConstants.EXTRAS_KEY_CONTENT_STYLE_PLAYABLE,
                MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_LIST_ITEM
            )
            // inside a list whose parent asks for grid items, the row would be drawn as a big tile
            putInt(
                MediaConstants.EXTRAS_KEY_CONTENT_STYLE_SINGLE_ITEM,
                MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_LIST_ITEM
            )
        }
        val metadata = MediaMetadata.Builder()
            .setTitle(title)
            // the car shows one of the two, depending on the screen
            .setSubtitle(subtitle)
            .setArtist(subtitle)
            .setIsBrowsable(true)
            .setIsPlayable(false)
            .setMediaType(MediaMetadata.MEDIA_TYPE_FOLDER_MIXED)
            .setArtworkUri("android.resource://${BuildConfig.APPLICATION_ID}/${R.drawable.ic_aa_downloaded}".toUri())
            .setExtras(extras)
            .build()
        val row = MediaItem.Builder()
            .setMediaId(ConstantsAA.DOWNLOADED_ID)
            .setMediaMetadata(metadata)
            .build()
        return LibraryResult.ofItemList(ImmutableList.of(row), null)
    }

    /** What a voice command found nothing for: the car shows it, whatever was playing goes on. */
    fun nothingFound(query: String): SessionError =
        SessionError(SessionError.ERROR_NOT_SUPPORTED, context.getString(R.string.aa_voice_nothing_found, query))

    /** What a voice command that needed the server says when the phone has no network or the server failed. */
    fun serverUnavailable(noNetwork: Boolean, serverName: String?): SessionError =
        SessionError(SessionError.ERROR_IO, serverTitle(noNetwork, serverName))

    private fun serverTitle(noNetwork: Boolean, serverName: String?): String = when {
        noNetwork -> context.getString(R.string.offline_sheet_network_title)
        !serverName.isNullOrBlank() -> context.getString(R.string.offline_sheet_server_title, serverName)
        else -> context.getString(R.string.offline_sheet_server_title_no_server)
    }
}
