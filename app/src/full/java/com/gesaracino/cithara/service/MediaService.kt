package com.gesaracino.cithara.service

import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.media3.cast.CastPlayer
import androidx.media3.cast.SessionAvailabilityListener
import androidx.media3.common.util.UnstableApi
import com.gesaracino.cithara.cast.CastMediaItemConverter
import com.gesaracino.cithara.core.coroutines.AppCoroutines
import com.gesaracino.cithara.core.network.NetworkGraph
import com.gesaracino.cithara.core.network.leftSignInNeeded
import com.gesaracino.cithara.library.LibraryGraph
import com.gesaracino.cithara.library.server.ActiveServer
import com.gesaracino.cithara.repository.AutomotiveRepository
import com.gesaracino.cithara.util.ConstantsAA
import com.google.android.gms.cast.framework.CastContext
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.launch

@UnstableApi
class MediaService : BaseMediaService(), SessionAvailabilityListener {
    private val automotiveRepository = AutomotiveRepository()
    private lateinit var castPlayer: CastPlayer
    private var activeServerJob: Job? = null
    private var listsJob: Job? = null
    private var signInJob: Job? = null

    @Suppress("DEPRECATION")
    private fun initializeCastPlayer() {
        if (GoogleApiAvailability.getInstance()
                .isGooglePlayServicesAvailable(this) == ConnectionResult.SUCCESS
        ) {
            CastContext.getSharedInstance(this, ContextCompat.getMainExecutor(this))
                .addOnSuccessListener { castContext ->
                    // The cast context arrives asynchronously and can come after onDestroy, for instance when Media3
                    // stops a restarted service at once; a player created then would never be released.
                    if (lifecycle.currentState == Lifecycle.State.DESTROYED) return@addOnSuccessListener
                    castPlayer = CastPlayer(castContext, CastMediaItemConverter { handOverName })
                    castPlayer.setSessionAvailabilityListener(this@MediaService)
                    initializePlayerListener(castPlayer)
                    if (castPlayer.isCastSessionAvailable)
                        setPlayer(sessionPlayer, castPlayer)
                }
        }
    }

    override fun getMediaLibrarySessionCallback(): MediaLibrarySession.Callback {
        if (sessionCallback == null) {
            sessionCallback = MediaLibrarySessionCallback(this, this, automotiveRepository)
        }
        return sessionCallback!!
    }

    /**
     * Signing in or switching server fixes what the car's sign-in screen or message row was about:
     * drop the error it holds and have it load the root again. Only changes count, not the first value.
     */
    private fun observeActiveServer() {
        activeServerJob?.cancel()
        activeServerJob = AppCoroutines.applicationScope.launch(Dispatchers.Main.immediate) {
            ActiveServer.serverId.drop(1).collect { reloadRootAfterSignInChange() }
        }
        listsJob?.cancel()
        listsJob = AppCoroutines.applicationScope.launch(Dispatchers.Main.immediate) {
            // another server in use, or the entry in use now another library (its purge): their lists are dropped
            merge(ActiveServer.serverId, LibraryGraph.serverChangeCounter.purgeStarts)
                .collect { automotiveRepository.forgetOtherLists() }
        }
        signInJob?.cancel()
        signInJob = AppCoroutines.applicationScope.launch(Dispatchers.Main.immediate) {
            var previous = NetworkGraph.offlineMode.status.value
            NetworkGraph.offlineMode.status.collect { current ->
                if (leftSignInNeeded(previous, current)) reloadRootAfterSignInChange()
                previous = current
            }
        }
    }

    private fun reloadRootAfterSignInChange() {
        mediaLibrarySession.clearReplicatedLibraryError()
        mediaLibrarySession.notifyChildrenChanged(ConstantsAA.ROOT_ID, Int.MAX_VALUE, null)
    }

    override fun onDestroy() {
        activeServerJob?.cancel()
        activeServerJob = null
        listsJob?.cancel()
        listsJob = null
        signInJob?.cancel()
        signInJob = null
        super.onDestroy()
    }

    override fun playerInitHook() {
        super.playerInitHook()
        observeActiveServer()
        initializeCastPlayer()
        if (this::castPlayer.isInitialized && castPlayer.isCastSessionAvailable)
            setPlayer(null, castPlayer)
    }

    override fun releasePlayers() {
        if (this::castPlayer.isInitialized) {
            castPlayer.setSessionAvailabilityListener(null)
            castPlayer.release()
        }
        automotiveRepository.deleteMetadata()
        super.releasePlayers()
    }

    override fun onCastSessionAvailable() {
        // From the session's player: a renderer may be the one playing, and the phone player is then empty.
        val current = sessionPlayer
        if (current.playWhenReady) castPlayer.playWhenReady = true
        setPlayer(current, castPlayer)
    }

    override fun onCastSessionUnavailable() {
        // A renderer selected from Cast already plays: it stays.
        if (sessionPlayer === castPlayer) setPlayer(castPlayer, exoplayer)
    }
}