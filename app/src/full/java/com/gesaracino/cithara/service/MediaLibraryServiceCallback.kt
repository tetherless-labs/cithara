package com.gesaracino.cithara.service

import android.content.Context
import android.os.Bundle
import android.provider.MediaStore
import android.util.Log
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaConstants
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionError
import com.gesaracino.cithara.App
import com.gesaracino.cithara.core.search.PlaylistMatcher
import com.gesaracino.cithara.library.server.SignedInAccount
import com.gesaracino.cithara.repository.AutomotiveRepository
import com.gesaracino.cithara.repository.CarLists
import com.gesaracino.cithara.repository.QueueRepository
import com.gesaracino.cithara.util.Constants
import com.gesaracino.cithara.util.ConstantsAA
import com.gesaracino.cithara.util.MappingUtil
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.FutureCallback
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.MoreExecutors
import com.google.common.util.concurrent.SettableFuture
import java.util.concurrent.Callable
import java.util.concurrent.CancellationException

private const val TAG = "MediaLibrarySessionCallback"

@UnstableApi
class MediaLibrarySessionCallback(
    context: Context,
    service: BaseMediaService,
    private val automotiveRepository: AutomotiveRepository,
    private val carInputs: CarBrowseInputs = CarBrowseInputs.production(context)
) : BaseSessionCallback(context, service) {
    private val fallback = CarBrowseFallback(carInputs)
    private val carMessages = CarBrowseMessages(context)

    init {
        MediaBrowserTree.initialize(context, automotiveRepository)
    }

    // ─────────────────────────────────────────────────────────────
    // Android Auto — browse
    // ─────────────────────────────────────────────────────────────

    override fun onGetLibraryRoot(
        session: MediaLibraryService.MediaLibrarySession,
        browser: MediaSession.ControllerInfo,
        params: MediaLibraryService.LibraryParams?
    ): ListenableFuture<LibraryResult<MediaItem>> {
        Log.d(TAG, "onGetLibraryRoot Start pkg=${browser.packageName}")
        // The car says how many children the root accepts; More takes the last place when Home is not a tab
        val rootChildrenLimit = params?.extras
            ?.getInt(MediaConstants.EXTRAS_KEY_ROOT_CHILDREN_LIMIT, AutoRootLayout.DEFAULT_ROOT_CHILDREN_LIMIT)
            ?: AutoRootLayout.DEFAULT_ROOT_CHILDREN_LIMIT
        MediaBrowserTree.buildTree(rootChildrenLimit)
        return Futures.immediateFuture(LibraryResult.ofItem(MediaBrowserTree.getRootItem(), params))
    }

    override fun onGetChildren(
        session: MediaLibraryService.MediaLibrarySession,
        browser: MediaSession.ControllerInfo,
        parentId: String,
        page: Int,
        pageSize: Int,
        params: MediaLibraryService.LibraryParams?
    ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> {
        Log.d(TAG, "onGetChildren parentId = $parentId")

        return guarded(CarBrowseFallback.needsServer(parentId), CarBrowseFallback.servesSaved(parentId)) {
            val asked = CarLists.origin()
            val paged = Futures.transform(MediaBrowserTree.getChildren(parentId), { result ->
                if (result.resultCode != LibraryResult.RESULT_SUCCESS) return@transform result

                val items = result.value ?: emptyList()
                // the whole list is what a tapped song builds its queue from, whatever page is shown
                CarLists.browsed(asked, items, CarBrowseFallback.needsServer(parentId))

                val paged = ChildrenPaging.slice(items, page, pageSize)
                if (paged === items) result else LibraryResult.ofItemList(paged, result.params)
            }, MoreExecutors.directExecutor())
            markDownloads(paged)
        }
    }

    /**
     * The song rows of a list answer carry what is on the phone ([MediaConstants.EXTRAS_KEY_DOWNLOAD_STATUS]),
     * so the car can show it. Reads Room, so it runs on the background executor, not on the thread that
     * completed the request. A list without songs, and an error, are returned as they are.
     */
    private fun markDownloads(
        future: ListenableFuture<LibraryResult<ImmutableList<MediaItem>>>
    ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> = Futures.transform(future, { result ->
        val items = result.value
        if (result.resultCode != LibraryResult.RESULT_SUCCESS || items.isNullOrEmpty()) return@transform result
        val songIds = items.filter { AutomotiveRepository.isSongRow(it) }.map { it.mediaId }
        if (songIds.isEmpty()) return@transform result
        val downloaded = runCatching { automotiveRepository.downloadedIds(songIds) }.getOrNull() ?: emptySet<String>()
        val marked = AutomotiveRepository.withDownloadStatus(items, downloaded)
        if (marked === items) result else LibraryResult.ofItemList(ImmutableList.copyOf(marked), result.params)
    }, carInputs.executor)

    // ─────────────────────────────────────────────────────────────
    // Android Auto — what the car shows instead of an error
    // ─────────────────────────────────────────────────────────────

    /**
     * Runs a browse or search [request] unless the phone already knows the answer: signed out is
     * the sign-in screen, and no network is the message row (for what needs the server). A request
     * that fails, by exception or by error, becomes the message row. An empty list and a list are
     * returned as they are. The message row is not a source of a queue, so it never reaches the cache.
     *
     * With no network, or the server marked unreachable, what the saved library answers, and the
     * folders the phone's HTTP cache holds ([savedServes]), are asked of the repository, which sends
     * no request. The message row stands in when nothing comes back: an empty list, an error or an
     * exception all mean nothing is saved or cached, so it says no connection with no network and
     * that the server does not answer when only the server is away. Online, a failed request is the
     * server's failure as before.
     */
    private fun guarded(
        needsServer: Boolean,
        savedServes: Boolean = false,
        request: () -> ListenableFuture<LibraryResult<ImmutableList<MediaItem>>>
    ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> {
        val before = fallback.beforeRequest(needsServer, savedServes)
        substitute(before)?.let { return it }

        val letThrough = before == CarBrowseFallback.Verdict.SAVED_LIBRARY

        val future = try {
            request()
        } catch (e: Exception) {
            Futures.immediateFailedFuture(e)
        }

        val recovered = Futures.catchingAsync(
            future,
            Throwable::class.java,
            { t ->
                Log.w(TAG, "Request failed: ${t?.message}")
                val verdict = if (letThrough) fallback.whenSavedIsEmpty() else fallback.afterFailure(needsServer)
                substitute(verdict) ?: Futures.immediateFailedFuture(t)
            },
            MoreExecutors.directExecutor()
        )

        return Futures.transformAsync(
            recovered,
            { result ->
                // nothing saved or cached (empty, or an error): the message row opens Downloads, a blank screen would not
                val nothingSaved = letThrough && (isEmptyList(result) || result.resultCode != LibraryResult.RESULT_SUCCESS)
                val verdict = if (nothingSaved) fallback.whenSavedIsEmpty() else fallback.afterResult(needsServer, result)
                substitute(verdict) ?: Futures.immediateFuture(result)
            },
            MoreExecutors.directExecutor()
        )
    }

    private fun isEmptyList(result: LibraryResult<ImmutableList<MediaItem>>): Boolean =
        result.resultCode == LibraryResult.RESULT_SUCCESS && result.value.isNullOrEmpty()

    /** What is shown in place of the request for [verdict], or null to go on with the request. */
    private fun substitute(
        verdict: CarBrowseFallback.Verdict
    ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>>? = when (verdict) {
        CarBrowseFallback.Verdict.PROCEED, CarBrowseFallback.Verdict.SAVED_LIBRARY -> null
        CarBrowseFallback.Verdict.SIGN_IN ->
            Futures.immediateFuture(carMessages.signIn(carInputs.openAppIntent()))
        CarBrowseFallback.Verdict.NO_PODCAST_LIST ->
            Futures.immediateFuture(carMessages.noPodcastList())
        CarBrowseFallback.Verdict.NO_NETWORK ->
            Futures.immediateFuture(carMessages.messageRow(noNetwork = true, serverName = null))
        CarBrowseFallback.Verdict.SERVER_FAILED ->
            // the name may come from the database: not on the thread that completed the request
            Futures.transform(
                Futures.submit(
                    Callable { runCatching { carInputs.serverName() }.getOrNull() },
                    carInputs.executor
                ),
                { name -> carMessages.messageRow(noNetwork = false, serverName = name, status = carInputs.connectionStatus()) },
                MoreExecutors.directExecutor()
            )
    }

    // ─────────────────────────────────────────────────────────────
    // Android Auto — queue resolution
    // ─────────────────────────────────────────────────────────────

    override fun onSetMediaItems(
        mediaSession: MediaSession,
        controller: MediaSession.ControllerInfo,
        mediaItems: List<MediaItem>,
        startIndex: Int,
        startPositionMs: Long
    ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
        Log.d(TAG, "onSetMediaItems")
        val firstItem = mediaItems.firstOrNull()
            ?: return super.onSetMediaItems(mediaSession, controller, mediaItems, startIndex, startPositionMs)

        Log.d(TAG, "mediaId = ${firstItem.mediaId}, startIndex = $startIndex, startPositionMs = $startPositionMs")

        if (isRadio(firstItem)) {
            // the saved queue gives way to the station only once there is one to play
            return Futures.transform(
                super.onSetMediaItems(mediaSession, controller, mediaItems, 0, 0),
                { resolved ->
                    QueueRepository().deleteAll()
                    resolved
                },
                MoreExecutors.directExecutor()
            )
        }

        val voiceRequest = voiceRequestOf(firstItem)
        if (voiceRequest != null) {
            return Futures.transform(
                resolveVoiceQuery(mediaSession, voiceRequest),
                { resolved ->
                    saveQueue(resolved.mediaItems, resolved.startIndex, resolved.startPositionMs)
                    resolved
                },
                MoreExecutors.directExecutor()
            )
        }

        val futureQueue = resolveQueueForItem(mediaSession, controller, firstItem, mediaItems)

        // The app's screens and its remote control save the queues they give, as they must where no session does; the
        // saved queue they put back into an empty player is not a new one. An episode asks to be saved here.
        val saves = controller.packageName != context.packageName ||
            (mediaItems.size == 1 && firstItem.requestMetadata.extras?.getBoolean(Constants.SESSION_SAVES_QUEUE) == true)

        return Futures.transform(
            futureQueue,
            { resolvedItems ->
                if (saves && !resolvedItems.isNullOrEmpty()) {
                    saveQueue(resolvedItems, startIndex, startPositionMs)
                }
                MediaSession.MediaItemsWithStartPosition(
                    resolvedItems ?: emptyList(),
                    startIndex,
                    startPositionMs
                )
            },
            MoreExecutors.directExecutor()
        )
    }

    /** The new queue of a controller, saved with the song it starts at. */
    private fun saveQueue(items: List<MediaItem>, startIndex: Int, startPositionMs: Long) {
        val children = items.map { detagForQueue(it) }.mapNotNull { MappingUtil.mapToChild(it) }
        if (children.isEmpty()) return
        // a tapped song after the first is named by the first item, and the service starts it from its beginning
        val tapped = items.first().mediaMetadata.extras?.getInt(Constants.AA_START_INDEX, C.INDEX_UNSET) ?: C.INDEX_UNSET
        QueueRepository().replaceWith(
            children,
            if (tapped != C.INDEX_UNSET) tapped else startIndex,
            if (tapped == C.INDEX_UNSET) startPositionMs else 0
        )
    }

    private fun detagForQueue(item: MediaItem): MediaItem {
        val extras = item.mediaMetadata.extras?.let { Bundle(it) } ?: Bundle()
        extras.remove("parent_id")
        return item.buildUpon()
            .setMediaMetadata(
                item.mediaMetadata.buildUpon()
                    .setExtras(extras)
                    .build()
            )
            .build()
    }

    override fun onAddMediaItems(
        mediaSession: MediaSession,
        controller: MediaSession.ControllerInfo,
        mediaItems: List<MediaItem>
    ): ListenableFuture<List<MediaItem>> {
        Log.d(TAG, "onAddMediaItems")
        val firstItem = mediaItems.firstOrNull() ?: return Futures.immediateFuture(mediaItems)

        Log.d(TAG, "mediaId = ${firstItem.mediaId}")
        val extras = firstItem.requestMetadata.extras ?: firstItem.mediaMetadata.extras
        // Keys only: the extras hold the stream address ("uri"), which carries the credentials.
        Log.d(TAG, "extras: ${extras?.keySet()?.joinToString() ?: "null"}")

        if (isRadio(firstItem)) {
            Log.d(TAG, "Radio")
            return fetchRadioItem(mediaSession, controller, firstItem)
        }

        val voiceRequest = voiceRequestOf(firstItem)
        if (voiceRequest != null) {
            return Futures.transform(
                resolveVoiceQuery(mediaSession, voiceRequest),
                { it.mediaItems },
                MoreExecutors.directExecutor()
            )
        }

        return resolveQueueForItem(mediaSession, controller, firstItem, mediaItems)
    }

    private fun isRadio(item: MediaItem): Boolean {
        return item.mediaId.startsWith("ir-") ||
                item.mediaMetadata.extras?.getString("type", "") == Constants.MEDIA_TYPE_RADIO ||
                item.requestMetadata.extras?.getString("type", "") == Constants.MEDIA_TYPE_RADIO
    }

    /**
     * The station [firstItem] names, as the server lists it now, else the item as it came when it brings
     * its own address. By id alone it needs a list of the server in use, and an answer of that server.
     */
    private fun fetchRadioItem(
        mediaSession: MediaSession,
        controller: MediaSession.ControllerInfo,
        firstItem: MediaItem
    ): ListenableFuture<List<MediaItem>> {
        val hasAddress = hasAddress(firstItem)
        if (!mayPlayAsSent(controller, firstItem) || (!hasAddress && automotiveRepository.hasShownNoList())) {
            return refuse(mediaSession)
        }
        val asked = CarLists.origin()
        val askedBy = SignedInAccount.current()
        val mainExecutor = androidx.core.content.ContextCompat.getMainExecutor(context)
        val listed: ListenableFuture<List<MediaItem>> = Futures.catching(
            Futures.transform(
                automotiveRepository.internetRadioStations,
                { result ->
                    val selected = result?.value?.find { it.mediaId == firstItem.mediaId }
                    listOfNotNull(selected?.buildUpon()?.setMimeType(selected.localConfiguration?.mimeType)?.build())
                },
                mainExecutor
            ),
            Exception::class.java,
            { emptyList() },
            mainExecutor
        )
        return Futures.transformAsync(
            listed,
            { found ->
                val stations = if (CarLists.isCurrent(asked)) found else emptyList()
                when {
                    // An answer that arrives after a change of account is for the account that asked, and is dropped.
                    !SignedInAccount.isInUse(askedBy) ->
                        // The app's page that asked is closed by the change of account. Its "prepare" and "play" wait
                        // behind this answer, and after a refusal they would start the queue of the new account.
                        if (controller.packageName == context.packageName) SettableFuture.create() else refuse(mediaSession)
                    stations.isNotEmpty() -> Futures.immediateFuture(stations)
                    hasAddress -> Futures.immediateFuture(listOf(firstItem))
                    else -> refuse(mediaSession)
                }
            },
            mainExecutor
        )
    }

    private fun hasAddress(item: MediaItem): Boolean = !item.localConfiguration?.uri?.toString().isNullOrEmpty()

    /**
     * The app's own screens send what they hold, and "Undo" brings back a queue as it was, whatever account
     * made it (ADR-010). Any other controller plays an address only when the account in use made it.
     */
    private fun mayPlayAsSent(controller: MediaSession.ControllerInfo, item: MediaItem): Boolean =
        controller.packageName == context.packageName || isOfTheAccountInUse(item)

    /**
     * False for a stream or download address of another server or account. A file on the phone and a
     * station's address name no account; a completed download keeps the address it was stored with.
     */
    private fun isOfTheAccountInUse(item: MediaItem): Boolean {
        val uri = item.localConfiguration?.uri ?: return true
        val user = if (uri.isHierarchical) uri.getQueryParameter("u") else null
        if (user == null || uri.path?.contains("/rest/") != true) return true
        val client = App.getSubsonicClientInstance(false)
        if (uri.toString().startsWith(client.url) && user == client.params["u"]) return true
        return MappingUtil.getCachedDownloads()[item.mediaId]?.downloadUri == uri.toString()
    }

    /**
     * A selection that cannot be played: a failed request, which Media3 ignores, so that what plays goes
     * on and the saved queue stays, and the driver is told. Never an empty queue, never an item without
     * an address.
     */
    private fun <T : Any> refuse(mediaSession: MediaSession): ListenableFuture<T> {
        Log.w(TAG, "No list of the server in use holds the selection")
        sendError(mediaSession, carMessages.cannotPlay())
        return Futures.immediateFailedFuture(IllegalStateException("selection not available"))
    }

    /**
     * [answer], refused when it arrives with another server or library in use than at [asked], taken as the
     * request was made: its ids would be read as that one's songs (004-2).
     */
    private fun <T : Any> unlessSwitched(
        mediaSession: MediaSession,
        asked: CarLists.Request?,
        answer: ListenableFuture<T>
    ): ListenableFuture<T> = Futures.transformAsync(
        answer,
        { value -> if (asked?.isCurrent() == false) refuse(mediaSession) else Futures.immediateFuture(value) },
        MoreExecutors.directExecutor()
    )

    /**
     * The queue a tapped item stands for. A mix started from the car (Made for you, an artist's
     * instant mix) needs the server: with no network, or the server marked unreachable, no request
     * is sent and the future fails; a request that fails (an exception, or an error answer other
     * than an unknown id) fails it too. Media3 ignores a failed request, so what is playing keeps
     * playing and no queue is saved, and the driver is told why once ([tellAboutServerFailure]).
     */
    private fun resolveQueueForItem(
        mediaSession: MediaSession,
        controller: MediaSession.ControllerInfo,
        firstItem: MediaItem,
        mediaItems: List<MediaItem>
    ): ListenableFuture<List<MediaItem>> {
        Log.d(TAG, "Resolve queue for item")

        if (!mediaItems.all { mayPlayAsSent(controller, it) }) return refuse(mediaSession)

        val extras = firstItem.requestMetadata.extras ?: firstItem.mediaMetadata.extras
        val parentId = extras?.getString("parent_id")
        val browsed = if (parentId?.startsWith(ConstantsAA.QUEUE_CACHED_SOURCE) == true) {
            CarLists.browsedWith(firstItem.mediaId)
        } else {
            null
        }

        val futureQueue: ListenableFuture<List<MediaItem>> = when {
            browsed != null -> {
                Log.d(TAG, "Fetching AA list source tracks for $parentId")
                Futures.immediateFuture(browsed)
            }

            firstItem.mediaId.startsWith(ConstantsAA.INSTANTMIX_SOURCE) -> {
                Log.d(TAG, "Fetching instant mix for $firstItem.mediaId")

                val withoutPrefix = firstItem.mediaId.removePrefix(ConstantsAA.INSTANTMIX_SOURCE)
                val countStr = withoutPrefix.substringAfter("[").substringBefore("]")
                val artistId = withoutPrefix.substringAfter("]")
                val count = countStr.toIntOrNull() ?: ConstantsAA.NUMBER_OF_TRACKS_IN_SMALL_MIX

                // the row names an artist by id only: an id of the server in use, or nothing
                if (automotiveRepository.hasShownNoList()) {
                    tellAboutMixFailure(mediaSession)
                    return Futures.immediateFailedFuture(IllegalStateException("selection not available"))
                }
                resolveMix(mediaSession) { automotiveRepository.getInstantMix(artistId, count) }
            }

            firstItem.mediaId.startsWith(ConstantsAA.MADE_FOR_YOU_SOURCE) -> {
                Log.d(TAG, "Fetching MadeForYou for $firstItem.mediaId")

                val withoutPrefix = firstItem.mediaId.removePrefix(ConstantsAA.MADE_FOR_YOU_SOURCE)
                val countStr = withoutPrefix.substringAfter("[").substringBefore("]")
                val mixType = withoutPrefix.substringAfter("]")
                val count = countStr.toIntOrNull() ?: ConstantsAA.NUMBER_OF_TRACKS_IN_SMALL_MIX

                resolveMix(mediaSession) { automotiveRepository.getMadeForYou(mixType, count) }
            }

            else -> {
                Log.d(TAG, "Fallback queue for item ${firstItem.mediaId}")
                // an item known by its id only stands for the newest list of the server in use that holds it
                val resolvedItems = mediaItems.flatMap { item ->
                    if (hasAddress(item)) listOf(item) else automotiveRepository.getNewestListWith(item.mediaId)
                }
                if (resolvedItems.isEmpty()) return refuse(mediaSession)
                Futures.immediateFuture(resolvedItems)
            }
        }

        return Futures.transform(
            futureQueue,
            { resolvedItems ->
                if (resolvedItems.isEmpty()) return@transform resolvedItems

                val startIndex = resolvedItems.indexOfFirst { it.mediaId == firstItem.mediaId }
                Log.d(TAG, "Start index for clicked item ${firstItem.mediaId} = $startIndex")
                if (startIndex <= 0) return@transform resolvedItems

                val children = resolvedItems.mapNotNull { MappingUtil.mapToChild(it) }
                if (children.isNotEmpty()) {
                    QueueRepository().insertAll(children, true, 0)
                }

                val firstResolved = resolvedItems[0]
                val extras = (firstResolved.mediaMetadata.extras ?: Bundle()).apply {
                    putInt(Constants.AA_START_INDEX, startIndex)
                }
                val newFirstResolved = firstResolved.buildUpon()
                    .setMediaMetadata(firstResolved.mediaMetadata.buildUpon().setExtras(extras).build())
                    .build()

                val updatedResolved = resolvedItems.toMutableList()
                updatedResolved[0] = newFirstResolved
                updatedResolved
            },
            MoreExecutors.directExecutor()
        )
    }

    /**
     * The items of a mix, asked of the server with [request]. Offline: no request, no extender, a
     * failed future. Otherwise the answer is mapped like [itemsOf] does (an unknown id is an empty
     * list), and whatever fails tells the driver, once.
     */
    private fun resolveMix(
        mediaSession: MediaSession,
        request: () -> ListenableFuture<LibraryResult<ImmutableList<MediaItem>>>
    ): ListenableFuture<List<MediaItem>> {
        val asked: CarLists.Request? = automotiveRepository.newList()
        val resolved: ListenableFuture<List<MediaItem>> = try {
            if (carInputs.isOffline()) {
                Futures.immediateFailedFuture(VoiceQueryFailure(VoiceFailureReason.SERVER))
            } else {
                // connect handle
                MediaServiceExtensionRegistry.handler = TracksChangedExtension(automotiveRepository)
                itemsOf(request())
            }
        } catch (e: Exception) {
            Futures.immediateFailedFuture(e)
        }
        Futures.addCallback(resolved, object : FutureCallback<List<MediaItem>> {
            override fun onSuccess(result: List<MediaItem>?) = Unit

            override fun onFailure(t: Throwable) {
                if (t is CancellationException) return
                Log.w(TAG, "Mix failed: $t")
                val signedOut = (t as? VoiceQueryFailure)?.reason == VoiceFailureReason.SIGNED_OUT
                if (signedOut) tellAboutSignIn(mediaSession) else tellAboutMixFailure(mediaSession)
            }
        }, MoreExecutors.directExecutor())
        return unlessSwitched(mediaSession, asked, resolved)
    }

    // ─────────────────────────────────────────────────────────────
    // Android Auto — voice queries ("Hey Google, play ... on Cithara")
    // ─────────────────────────────────────────────────────────────

    /**
     * What was asked: the spoken [query], the playlist or genre name when the platform said so,
     * and the [structured] title, album or artist when it gave those.
     */
    private class VoiceRequest(
        val query: String,
        val focus: VoiceFocus,
        val name: String,
        val structured: StructuredVoiceRequest? = null
    )

    /** Why a voice query plays nothing. */
    private enum class VoiceFailureReason { NOTHING_FOUND, SIGNED_OUT, SERVER }

    private class VoiceQueryFailure(val reason: VoiceFailureReason) :
        Exception("Voice query failed: $reason")

    private fun voiceQueryOf(item: MediaItem): String? {
        val query = item.requestMetadata.searchQuery ?: return null
        return if (item.mediaId.isBlank()) query.trim() else null
    }

    private fun voiceRequestOf(item: MediaItem): VoiceRequest? {
        val query = voiceQueryOf(item) ?: return null
        val extras = item.requestMetadata.extras ?: item.mediaMetadata.extras
        val focus = VoiceFocus.of(extras?.getString(MediaStore.EXTRA_MEDIA_FOCUS))
        val spokenName = when (focus) {
            VoiceFocus.PLAYLIST -> extras?.getString(MediaStore.EXTRA_MEDIA_PLAYLIST)
            VoiceFocus.GENRE -> extras?.getString(MediaStore.EXTRA_MEDIA_GENRE)
            else -> null
        }?.trim()
        val structured = VoiceQueryRouter.structuredRequest(
            focus,
            extras?.getString(MediaStore.EXTRA_MEDIA_TITLE),
            extras?.getString(MediaStore.EXTRA_MEDIA_ARTIST),
            extras?.getString(MediaStore.EXTRA_MEDIA_ALBUM)
        )
        // without a spoken phrase the name that was asked for stands in for it
        val phrase = if (query.isEmpty() && structured != null) structured.searchTerm else query
        return VoiceRequest(phrase, focus, if (spokenName.isNullOrEmpty()) phrase else spokenName, structured)
    }

    /**
     * Resolves a voice query to a queue and the index to start at. The future fails when nothing
     * playable was found (no match, empty album, server or network error): Media3 ignores a failed
     * request, so whatever is playing keeps playing instead of the player being cleared. The driver
     * is told why through [MediaSession.sendError].
     *
     * Signed out, or the phone has no network: answered at once, without asking the server.
     */
    private fun resolveVoiceQuery(
        mediaSession: MediaSession,
        request: VoiceRequest
    ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
        Log.d(TAG, "Resolving voice query \"${request.query}\" focus=${request.focus}")

        val asked: CarLists.Request? = automotiveRepository.newList()
        val resolved: ListenableFuture<MediaSession.MediaItemsWithStartPosition> = try {
            when {
                !carInputs.isSignedIn() ->
                    Futures.immediateFailedFuture(VoiceQueryFailure(VoiceFailureReason.SIGNED_OUT))
                carInputs.isOffline() -> resolveOfflineVoiceQuery(request)
                else -> resolveVoiceQuery(request)
            }
        } catch (e: Exception) {
            Futures.immediateFailedFuture(e)
        }

        Futures.addCallback(resolved, object : FutureCallback<MediaSession.MediaItemsWithStartPosition> {
            override fun onSuccess(result: MediaSession.MediaItemsWithStartPosition?) = Unit

            override fun onFailure(t: Throwable) {
                if (t !is CancellationException) tellTheDriver(mediaSession, request.query, t)
            }
        }, MoreExecutors.directExecutor())
        return unlessSwitched(mediaSession, asked, resolved)
    }

    /**
     * With no network, or the server marked unreachable: the downloaded songs that match what was
     * asked for (the title, album or artist the platform gave, else the phrase), no request. Nothing
     * downloaded matches is the server failure, which tells the driver why ([tellTheDriver]).
     */
    private fun resolveOfflineVoiceQuery(request: VoiceRequest): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
        val term = request.structured?.searchTerm ?: request.query
        val unavailable = VoiceQueryFailure(VoiceFailureReason.SERVER)
        if (term.isBlank()) return Futures.immediateFailedFuture(unavailable)

        val saved = automotiveRepository.searchSaved(term)
            ?: return Futures.immediateFailedFuture(unavailable)
        return Futures.transformAsync(
            saved,
            { result ->
                val songs = (result.value ?: ImmutableList.of<MediaItem>()).filter { it.mediaMetadata.isPlayable == true }
                val route = request.structured?.let { VoiceQueryRouter.routeStructured(it, songs) }
                    ?: VoiceQueryRouter.route(request.query.ifBlank { term }, songs)
                val playable = (route as? VoiceRoute.Songs)?.songs.orEmpty()
                if (playable.isEmpty()) {
                    Futures.immediateFailedFuture<MediaSession.MediaItemsWithStartPosition>(unavailable)
                } else {
                    play(VoiceRoute.Songs(playable), request.query.ifBlank { term })
                }
            },
            MoreExecutors.directExecutor()
        )
    }

    private fun resolveVoiceQuery(request: VoiceRequest): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
        val query = request.query

        val routed: ListenableFuture<MediaSession.MediaItemsWithStartPosition> = when {
            request.focus == VoiceFocus.PLAYLIST && request.name.isNotEmpty() ->
                Futures.transformAsync(
                    itemsOf(automotiveRepository.getPlaylists(ConstantsAA.PLAYLIST_ID)),
                    { playlists -> play(VoiceQueryRouter.routeFocused(request.focus, request.name, playlists), query) },
                    MoreExecutors.directExecutor()
                )

            request.focus == VoiceFocus.GENRE && request.name.isNotEmpty() ->
                Futures.transformAsync(
                    itemsOf(automotiveRepository.getGenres(ConstantsAA.GENRES_ID)),
                    { genres -> play(VoiceQueryRouter.routeFocused(request.focus, request.name, genres), query) },
                    MoreExecutors.directExecutor()
                )

            // the title, album or artist the platform gave, before the whole phrase; a server
            // failure here is the answer, the phrase search would only fail the same way
            request.structured != null -> {
                val structured = request.structured
                Futures.transformAsync(
                    itemsOf(automotiveRepository.search(structured.searchTerm, ConstantsAA.ALBUM_ID, ConstantsAA.ARTIST_ID)),
                    { found ->
                        val route = VoiceQueryRouter.routeStructured(structured, found)
                        when {
                            route != null -> play(route, structured.searchTerm)
                            // the same search again would give the same answer
                            PlaylistMatcher.normalize(query) == PlaylistMatcher.normalize(structured.searchTerm) ->
                                retryWithoutAppName(query, playWholePhrase(query, found))
                            else -> retryWithoutAppName(query, searchWholePhrase(query))
                        }
                    },
                    MoreExecutors.directExecutor()
                )
            }

            // "Play some music" without specifics: same behaviour as the Random browse node
            query.isEmpty() ->
                startingAnywhere(itemsOf(automotiveRepository.getRandomSongs(ConstantsAA.MAX_SHUFFLE_ITEMS)))

            else -> retryWithoutAppName(query, searchWholePhrase(query))
        }

        return Futures.transformAsync(
            routed,
            { resolved ->
                if (resolved.mediaItems.isEmpty()) {
                    Log.w(TAG, "Voice query \"$query\" found nothing playable, keeping current playback")
                    Futures.immediateFailedFuture(VoiceQueryFailure(VoiceFailureReason.NOTHING_FOUND))
                } else {
                    Futures.immediateFuture(resolved)
                }
            },
            MoreExecutors.directExecutor()
        )
    }

    /**
     * When the whole-phrase routing of [query] ([first]) found nothing playable, once more with the
     * app name the recognizer left at the end of the phrase removed ("bossa nova citara"). A failed
     * request is not retried: the retry would fail the same way.
     */
    private fun retryWithoutAppName(
        query: String,
        first: ListenableFuture<MediaSession.MediaItemsWithStartPosition>
    ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> =
        Futures.transformAsync(
            first,
            { resolved ->
                val stripped = if (resolved.mediaItems.isEmpty()) VoiceQueryRouter.withoutAppName(query) else null
                if (stripped == null) {
                    Futures.immediateFuture(resolved)
                } else {
                    Log.d(TAG, "Voice query \"$query\" found nothing, trying \"$stripped\"")
                    searchWholePhrase(stripped)
                }
            },
            MoreExecutors.directExecutor()
        )

    /** Searches the spoken [query] as a whole and plays what the results say. */
    private fun searchWholePhrase(query: String): ListenableFuture<MediaSession.MediaItemsWithStartPosition> =
        Futures.transformAsync(
            itemsOf(automotiveRepository.search(query, ConstantsAA.ALBUM_ID, ConstantsAA.ARTIST_ID)),
            { matches -> playWholePhrase(query, matches) },
            MoreExecutors.directExecutor()
        )

    /** Plays what the search [matches] of the spoken [query] say. */
    private fun playWholePhrase(
        query: String,
        matches: List<MediaItem>
    ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
        if (!VoiceQueryRouter.needsLists(query, matches)) {
            return play(VoiceQueryRouter.route(query, matches), query)
        }
        // a list that can't be had is an empty list: the other routes still work
        return Futures.transformAsync(
            Futures.allAsList(
                optionalItemsOf { automotiveRepository.getPlaylists(ConstantsAA.PLAYLIST_ID) },
                optionalItemsOf { automotiveRepository.getGenres(ConstantsAA.GENRES_ID) }
            ),
            { lists -> play(VoiceQueryRouter.route(query, matches, lists[0], lists[1]), query) },
            MoreExecutors.directExecutor()
        )
    }

    private fun play(route: VoiceRoute, query: String):ListenableFuture<MediaSession.MediaItemsWithStartPosition> =
        when (route) {
            is VoiceRoute.Artist -> startingAnywhere(
                Futures.transform(
                    itemsOf(automotiveRepository.getInstantMix(route.artistId)),
                    { items ->
                        // connect handle so the mix keeps extending itself during playback;
                        // only once there is a mix, so a failed request leaves the current
                        // queue alone. It stays idle when the artist falls back to an album
                        if (items.isNotEmpty()) {
                            MediaServiceExtensionRegistry.handler = TracksChangedExtension(automotiveRepository)
                        }
                        items
                    },
                    MoreExecutors.directExecutor()
                )
            )

            is VoiceRoute.Album -> startingAnywhere(itemsOf(automotiveRepository.getAlbumTracks(route.albumId)))

            // the Android Auto shuffle setting for playlists is applied by the repository
            is VoiceRoute.Playlist -> startingAnywhere(itemsOf(automotiveRepository.getPlaylistSongs(route.playlistId)))

            is VoiceRoute.Genre -> startingAnywhere(
                itemsOf(automotiveRepository.getSongsByGenre(route.genre, ConstantsAA.MAX_SHUFFLE_ITEMS, true))
            )

            // explicit start index, so the requested song plays first even with shuffle on
            is VoiceRoute.Songs -> Futures.immediateFuture(
                MediaSession.MediaItemsWithStartPosition(
                    route.songs,
                    VoiceQueryRouter.songStartIndex(query, route.songs),
                    0
                )
            )
        }

    /**
     * Tells the session, and so the car, why [query] plays nothing. The error goes out on the
     * session's application thread, the future may have completed on any other.
     */
    private fun tellTheDriver(mediaSession: MediaSession, query: String, failure: Throwable) {
        Log.w(TAG, "Voice query \"$query\" failed: $failure")
        val reason = (failure as? VoiceQueryFailure)?.reason ?: VoiceFailureReason.SERVER
        runCatching {
            when (reason) {
                VoiceFailureReason.NOTHING_FOUND ->
                    // "No results for “”" says nothing: an empty query has no message
                    if (query.isNotEmpty()) sendError(mediaSession, carMessages.nothingFound(query))

                VoiceFailureReason.SIGNED_OUT -> tellAboutSignIn(mediaSession)

                VoiceFailureReason.SERVER -> tellAboutServerFailure(mediaSession)
            }
        }.onFailure { Log.w(TAG, "Could not tell the driver: $it") }
    }

    /**
     * The sign-in notice, with the action that opens the app. Shared by voice queries and mixes: the code is
     * AUTHENTICATION_EXPIRED, as for the browse sign-in state (see [SessionNotices.signIn]); sent non-fatal; observed on the head unit
     * (Android Auto 18.1), not documented: it is not displayed.
     */
    private fun tellAboutSignIn(mediaSession: MediaSession) {
        runCatching {
            sendError(mediaSession, carMessages.mixSignIn(carInputs.openAppIntent()))
        }.onFailure { Log.w(TAG, "Could not tell the driver: $it") }
    }

    /**
     * A mix that failed: "No connection" without a network, the server's title when the server is marked
     * unreachable, otherwise the mix wording the instant-mix button uses.
     */
    private fun tellAboutMixFailure(mediaSession: MediaSession) {
        if (!carInputs.isDeviceConnected() || carInputs.isServerUnreachable()) {
            tellAboutServerFailure(mediaSession)
        } else {
            runCatching { sendError(mediaSession, carMessages.mixFailed()) }
                .onFailure { Log.w(TAG, "Could not tell the driver: $it") }
        }
    }

    /** "No network", or the server's name when the device is connected. Shared by voice queries and mixes. */
    private fun tellAboutServerFailure(mediaSession: MediaSession) {
        runCatching {
            if (!carInputs.isDeviceConnected()) {
                sendError(mediaSession, carMessages.serverUnavailable(noNetwork = true, serverName = null))
            } else {
                // the name may come from the database: not on the thread that completed the request
                carInputs.executor.execute {
                    runCatching {
                        val name = runCatching { carInputs.serverName() }.getOrNull()
                        sendError(mediaSession, carMessages.serverUnavailable(noNetwork = false, serverName = name, status = carInputs.connectionStatus()))
                    }.onFailure { Log.w(TAG, "Could not tell the driver: $it") }
                }
            }
        }.onFailure { Log.w(TAG, "Could not tell the driver: $it") }
    }

    private fun sendError(mediaSession: MediaSession, error: SessionError) {
        carInputs.mainExecutor.execute {
            sendNotice(mediaSession, error, TAG)
        }
    }

    /**
     * The items of a list answer. An answer without items is an empty list, the server not
     * accepting the credentials is [VoiceFailureReason.SIGNED_OUT], any other error or an exception
     * is [VoiceFailureReason.SERVER]. An id the server doesn't know ([SessionError.ERROR_BAD_VALUE])
     * is nothing found, not a server that is down.
     */
    private fun itemsOf(
        future: ListenableFuture<LibraryResult<ImmutableList<MediaItem>>>
    ): ListenableFuture<List<MediaItem>> {
        return Futures.transform(
            future,
            { result ->
                val code = result?.resultCode
                if (code == null || code == LibraryResult.RESULT_SUCCESS) {
                    result?.value ?: emptyList()
                } else if (code == SessionError.ERROR_BAD_VALUE) {
                    emptyList()
                } else if (code == SessionError.ERROR_SESSION_AUTHENTICATION_EXPIRED) {
                    throw VoiceQueryFailure(VoiceFailureReason.SIGNED_OUT)
                } else {
                    throw VoiceQueryFailure(VoiceFailureReason.SERVER)
                }
            },
            MoreExecutors.directExecutor()
        )
    }

    /** Like [itemsOf], but a list that can't be had is an empty list. */
    private fun optionalItemsOf(
        request: () -> ListenableFuture<LibraryResult<ImmutableList<MediaItem>>>?
    ): ListenableFuture<List<MediaItem>> {
        val future = runCatching { request() }.getOrNull() ?: return Futures.immediateFuture(emptyList())
        return Futures.catching(
            itemsOf(future),
            Throwable::class.java,
            { emptyList() },
            MoreExecutors.directExecutor()
        )
    }

    private fun startingAnywhere(
        future: ListenableFuture<List<MediaItem>>
    ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
        return Futures.transform(
            future,
            { MediaSession.MediaItemsWithStartPosition(it, C.INDEX_UNSET, C.TIME_UNSET) },
            MoreExecutors.directExecutor()
        )
    }

    // ─────────────────────────────────────────────────────────────
    // Android Auto — search
    // ─────────────────────────────────────────────────────────────

    override fun onSearch(
        session: MediaLibraryService.MediaLibrarySession,
        browser: MediaSession.ControllerInfo,
        query: String,
        params: MediaLibraryService.LibraryParams?
    ): ListenableFuture<LibraryResult<Void>> {
        session.notifySearchResultChanged(browser, query, 60, params)
        return Futures.immediateFuture(LibraryResult.ofVoid())
    }

    override fun onGetSearchResult(
        session: MediaLibraryService.MediaLibrarySession,
        browser: MediaSession.ControllerInfo,
        query: String,
        page: Int,
        pageSize: Int,
        params: MediaLibraryService.LibraryParams?
    ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> {
        // Offline the car searches what is downloaded (OUX-3.05): the server is not asked
        val verdict = fallback.beforeRequest(needsServer = true, savedServes = true)
        if (verdict == CarBrowseFallback.Verdict.SAVED_LIBRARY) return searchSaved(query)
        return guarded(needsServer = true) { markDownloads(MediaBrowserTree.search(query)) }
    }

    /** The downloaded songs that match [query]; the message row when there are none. */
    private fun searchSaved(query: String): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> {
        val saved = runCatching { automotiveRepository.searchSaved(query) }.getOrNull()
            ?: Futures.immediateFailedFuture(IllegalStateException("Offline search did not start"))
        val answered = Futures.catching(
            saved,
            Throwable::class.java,
            { t ->
                Log.w(TAG, "Offline search failed: ${t?.message}")
                LibraryResult.ofError<ImmutableList<MediaItem>>(SessionError.ERROR_UNKNOWN)
            },
            MoreExecutors.directExecutor()
        )
        return Futures.transformAsync(
            answered,
            { result ->
                when {
                    // the search ran and found nothing: the phone's search heading
                    result.resultCode == LibraryResult.RESULT_SUCCESS && isEmptyList(result) -> noMatchRow()
                    // the search did not run: it says nothing about matches, so the status title, as before
                    result.resultCode != LibraryResult.RESULT_SUCCESS ->
                        substitute(fallback.whenSavedIsEmpty()) ?: noMatchRow()
                    // every match is a download: the marks say so
                    else -> markDownloads(Futures.immediateFuture(result))
                }
            },
            MoreExecutors.directExecutor()
        )
    }

    /** The message row of an offline search that matched nothing: its heading is the phone's search text. */
    private fun noMatchRow(): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> {
        if (fallback.whenSavedIsEmpty() == CarBrowseFallback.Verdict.NO_NETWORK) {
            return Futures.immediateFuture(
                carMessages.messageRow(carMessages.noMatchHeading(noNetwork = true, serverName = null))
            )
        }
        // the name may come from the database: not on the thread that completed the request
        return Futures.transform(
            Futures.submit(
                Callable { runCatching { carInputs.serverName() }.getOrNull() },
                carInputs.executor
            ),
            { name -> carMessages.messageRow(carMessages.noMatchHeading(noNetwork = false, serverName = name)) },
            MoreExecutors.directExecutor()
        )
    }
}
