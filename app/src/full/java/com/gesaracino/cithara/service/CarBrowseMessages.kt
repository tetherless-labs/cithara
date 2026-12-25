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
import com.gesaracino.cithara.core.network.ConnectionStatus
import com.gesaracino.cithara.ui.feedback.PlaybackFailureText
import com.gesaracino.cithara.util.ConstantsAA
import com.gesaracino.cithara.util.PlaybackFailureReason
import com.google.common.collect.ImmutableList

/** What [CarBrowseFallback] decides to show, built from the app's strings. */
@UnstableApi
class CarBrowseMessages(private val context: Context) {

    private val notices = SessionNotices(context)

    /**
     * The sign-in error: the resolution extras (open the app) are sent, but Android Auto 18.1 draws no
     * button; it shows the sentence on the playback screen and "No items" while browsing. Legacy
     * browsers get it as a session error.
     */
    fun signIn(openAppIntent: PendingIntent): LibraryResult<ImmutableList<MediaItem>> =
        LibraryResult.ofError(notices.signIn(resolutionExtras(openAppIntent)))

    /**
     * The sign-in notice for a voice request or a mix started from the car: the same error as [signIn] (code
     * AUTHENTICATION_EXPIRED, text and open-the-app action). Observed on the head unit (Android Auto 18.1), not documented:
     * it is not displayed as a non-fatal notice.
     */
    fun mixSignIn(openAppIntent: PendingIntent): SessionError = notices.signIn(resolutionExtras(openAppIntent))

    /** A mix that failed with the phone online and the server not marked unreachable. */
    fun mixFailed(): SessionError = notices.mixFailed()

    /** A selection that no list of the server in use can be built from: the phone's "couldn't play" sentence. */
    fun cannotPlay(): SessionError =
        notices.playbackFailed(PlaybackFailureText.text(context, PlaybackFailureReason.OTHER, null))

    private fun resolutionExtras(openAppIntent: PendingIntent) = Bundle().apply {
        putString(
            MediaConstants.EXTRAS_KEY_ERROR_RESOLUTION_ACTION_LABEL_COMPAT,
            context.getString(R.string.aa_open_app_action)
        )
        putParcelable(MediaConstants.EXTRAS_KEY_ERROR_RESOLUTION_ACTION_INTENT_COMPAT, openAppIntent)
    }

    /**
     * A one-item list: a browsable row that opens Downloads, the section that works without the
     * server. The row is titled like the Downloads section, because the car titles the page it opens
     * after the row that was tapped; the message is the heading above the row. [serverName] is null
     * when there is no network or no name; [status] picks the words of the heading (see [SessionNotices.serverTitle]).
     */
    fun messageRow(
        noNetwork: Boolean,
        serverName: String?,
        status: ConnectionStatus? = null
    ): LibraryResult<ImmutableList<MediaItem>> = messageRow(notices.serverTitle(noNetwork, serverName, status))

    /** The message row with an explicit [heading]: the row itself (Downloads) is the same. */
    fun messageRow(heading: String): LibraryResult<ImmutableList<MediaItem>> {
        val title = context.getString(R.string.download_title_section)
        val subtitle = context.getString(R.string.aa_downloads_still_work)
        val extras = Bundle().apply {
            putString(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_GROUP_TITLE, heading)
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

    /** The message row of the Podcast node when the server answered without a list and nothing is downloaded. */
    fun noPodcastList(): LibraryResult<ImmutableList<MediaItem>> =
        messageRow(context.getString(R.string.podcast_list_missing))

    /** What a voice command found nothing for: the car shows it, whatever was playing goes on. */
    fun nothingFound(query: String): SessionError =
        notices.nothingFound(query)

    /** What a voice command that needed the server says when the phone has no network or the server failed. */
    fun serverUnavailable(noNetwork: Boolean, serverName: String?, status: ConnectionStatus? = null): SessionError =
        if (noNetwork) notices.noConnection() else notices.serverNotAnswering(serverName, status)

    /** The phone's text for an offline search that found nothing downloaded: no network, or the server silent. */
    fun noMatchHeading(noNetwork: Boolean, serverName: String?): String = when {
        noNetwork -> context.getString(R.string.search_offline_no_match)
        !serverName.isNullOrBlank() -> context.getString(R.string.search_server_silent_no_match, serverName)
        else -> context.getString(R.string.search_server_silent_no_match_no_name)
    }
}
