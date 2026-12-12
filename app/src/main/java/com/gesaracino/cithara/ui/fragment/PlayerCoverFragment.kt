package com.gesaracino.cithara.ui.fragment

import android.content.ComponentName
import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.annotation.OptIn
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.fragment.app.Fragment
import androidx.lifecycle.ViewModelProvider
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaBrowser
import androidx.media3.session.SessionToken
import com.gesaracino.cithara.databinding.InnerFragmentPlayerCoverBinding
import com.gesaracino.cithara.service.MediaManager
import com.gesaracino.cithara.lan.LanRemoteSession
import com.gesaracino.cithara.service.MediaService
import com.gesaracino.cithara.subsonic.models.Child
import com.gesaracino.cithara.ui.components.NowPlayingArtworkPager
import com.gesaracino.cithara.util.Constants
import com.gesaracino.cithara.viewmodel.PlayerBottomSheetViewModel
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.MoreExecutors

@OptIn(markerClass = [UnstableApi::class])
class PlayerCoverFragment : Fragment() {

    private var bind: InnerFragmentPlayerCoverBinding? = null
    private lateinit var playerBottomSheetViewModel: PlayerBottomSheetViewModel
    private var mediaBrowserListenableFuture: ListenableFuture<MediaBrowser>? = null
    private var mediaBrowser: MediaBrowser? = null

    private var queueItems by mutableStateOf<List<Child>>(emptyList())
    private var localQueue: List<Child> = emptyList()
    private var currentPlayingIndex by mutableIntStateOf(0)
    private var isRadioStation by mutableStateOf(false)
    private var radioStationArtworkUri by mutableStateOf<Uri?>(null)
    private var radioStationCoverArtId by mutableStateOf<String?>(null)

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        val binding = InnerFragmentPlayerCoverBinding.inflate(inflater, container, false)
        bind = binding

        playerBottomSheetViewModel = ViewModelProvider(requireActivity())[PlayerBottomSheetViewModel::class.java]

        binding.nowPlayingArtworkPager.apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent {
                NowPlayingArtworkPager(
                    queue = queueItems,
                    currentIndex = currentPlayingIndex,
                    isRadio = isRadioStation,
                    radioArtworkUri = radioStationArtworkUri,
                    radioCoverArtId = radioStationCoverArtId,
                    onPageSelected = pageSelected@ { page ->
                        if (page in queueItems.indices) {
                            if (LanRemoteSession.isActive()) {
                                if (LanRemoteSession.queueIsCurrent()) LanRemoteSession.routeEdit("select", page, page)
                                return@pageSelected
                            }
                            currentPlayingIndex = page
                            val browser = mediaBrowser
                            if (browser != null && browser.mediaItemCount > 0 && page in 0 until browser.mediaItemCount) {
                                browser.seekToDefaultPosition(page)
                                browser.play()
                            } else {
                                mediaBrowserListenableFuture?.let { future ->
                                    MediaManager.startQueue(future, queueItems, page)
                                }
                            }
                        }
                    }
                )
            }
        }

        observeQueue()

        return binding.root
    }

    override fun onStart() {
        super.onStart()
        initializeBrowser()
        bindMediaController()
    }

    override fun onStop() {
        releaseBrowser()
        super.onStop()
    }

    override fun onDestroyView() {
        super.onDestroyView()
        bind = null
    }

    private fun observeQueue() {
        playerBottomSheetViewModel.getQueueSong().observe(viewLifecycleOwner) { queue ->
            localQueue = queue?.map { it as Child } ?: emptyList()
            if (!LanRemoteSession.isActive()) queueItems = localQueue
        }
        LanRemoteSession.queueState().observe(viewLifecycleOwner) { if (LanRemoteSession.isActive()) refreshRemoteArtwork() }
        LanRemoteSession.state().observe(viewLifecycleOwner) { state ->
            if (state.active) refreshRemoteArtwork()
            else {
                queueItems = localQueue
                mediaBrowser?.let { updatePlaybackState(it.mediaMetadata, it.currentMediaItemIndex) }
            }
        }
        playerBottomSheetViewModel.getLiveMedia().observe(viewLifecycleOwner) { song ->
            if (!LanRemoteSession.isActive() && song != null && queueItems.isNotEmpty()) {
                val idx = queueItems.indexOfFirst { it.id == song.id }
                if (idx >= 0 && idx != currentPlayingIndex) {
                    currentPlayingIndex = idx
                }
            }
        }
    }

    private fun refreshRemoteArtwork() {
        val state = LanRemoteSession.current()
        isRadioStation = false
        queueItems = if (LanRemoteSession.queueIsCurrent()) LanRemoteSession.queueItems()
            else if (state.count > 0) listOf(LanRemoteSession.currentSong()) else emptyList()
        currentPlayingIndex = if (LanRemoteSession.queueIsCurrent()) state.index.coerceAtLeast(0) else 0
    }

    private fun initializeBrowser() {
        mediaBrowserListenableFuture = MediaBrowser.Builder(
            requireContext(),
            SessionToken(requireContext(), ComponentName(requireContext(), MediaService::class.java))
        ).buildAsync()
    }

    private fun releaseBrowser() {
        mediaBrowserListenableFuture?.let { MediaBrowser.releaseFuture(it) }
        mediaBrowserListenableFuture = null
        mediaBrowser = null
    }

    private fun bindMediaController() {
        mediaBrowserListenableFuture?.let { future ->
            future.addListener({
                try {
                    val browser = future.get()
                    mediaBrowser = browser
                    setMediaBrowserListener(browser)
                } catch (e: Exception) {
                    e.printStackTrace()
                }
            }, MoreExecutors.directExecutor())
        }
    }

    private fun setMediaBrowserListener(browser: MediaBrowser) {
        updatePlaybackState(browser.mediaMetadata, browser.currentMediaItemIndex)

        browser.addListener(object : Player.Listener {
            override fun onMediaMetadataChanged(mediaMetadata: MediaMetadata) {
                updatePlaybackState(mediaMetadata, browser.currentMediaItemIndex)
            }

            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                updatePlaybackState(browser.mediaMetadata, browser.currentMediaItemIndex)
            }
        })
    }

    private fun updatePlaybackState(mediaMetadata: MediaMetadata, itemIndex: Int) {
        if (LanRemoteSession.isActive()) return
        if ((mediaBrowser?.mediaItemCount ?: 0) == 0) return
        val extras = mediaMetadata.extras
        val isRadio = extras != null && Constants.MEDIA_TYPE_RADIO == extras.getString("type")

        isRadioStation = isRadio
        radioStationArtworkUri = mediaMetadata.artworkUri
        radioStationCoverArtId = extras?.getString("coverArtId")

        val mediaId = mediaBrowser?.currentMediaItem?.mediaId ?: extras?.getString("id")
        if (mediaId != null && queueItems.isNotEmpty()) {
            val idx = queueItems.indexOfFirst { it.id == mediaId }
            if (idx >= 0) {
                currentPlayingIndex = idx
                return
            }
        }
        currentPlayingIndex = itemIndex.coerceAtLeast(0)
    }
}
