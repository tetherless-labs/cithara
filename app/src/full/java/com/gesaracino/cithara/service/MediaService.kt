package com.gesaracino.cithara.service

import androidx.core.content.ContextCompat
import androidx.media3.cast.CastPlayer
import androidx.media3.cast.SessionAvailabilityListener
import androidx.media3.common.util.UnstableApi
import com.gesaracino.cithara.cast.CastMediaItemConverter
import com.gesaracino.cithara.core.coroutines.AppCoroutines
import com.gesaracino.cithara.library.server.ActiveServer
import com.gesaracino.cithara.repository.AutomotiveRepository
import com.gesaracino.cithara.util.ConstantsAA
import com.google.android.gms.cast.framework.CastContext
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch

@UnstableApi
class MediaService : BaseMediaService(), SessionAvailabilityListener {
    private val automotiveRepository = AutomotiveRepository()
    private lateinit var castPlayer: CastPlayer
    private var activeServerJob: Job? = null

    @Suppress("DEPRECATION")
    private fun initializeCastPlayer() {
        if (GoogleApiAvailability.getInstance()
                .isGooglePlayServicesAvailable(this) == ConnectionResult.SUCCESS
        ) {
            CastContext.getSharedInstance(this, ContextCompat.getMainExecutor(this))
                .addOnSuccessListener { castContext ->
                    castPlayer = CastPlayer(castContext, CastMediaItemConverter())
                    castPlayer.setSessionAvailabilityListener(this@MediaService)
                    initializePlayerListener(castPlayer)
                    if (castPlayer.isCastSessionAvailable)
                        setPlayer(mediaLibrarySession.player, castPlayer)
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
            ActiveServer.serverId.drop(1).collect {
                mediaLibrarySession.clearReplicatedLibraryError()
                mediaLibrarySession.notifyChildrenChanged(ConstantsAA.ROOT_ID, Int.MAX_VALUE, null)
            }
        }
    }

    override fun onDestroy() {
        activeServerJob?.cancel()
        activeServerJob = null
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
        if (exoplayer.playWhenReady) castPlayer.playWhenReady = true
        setPlayer(exoplayer, castPlayer)
    }

    override fun onCastSessionUnavailable() {
        setPlayer(castPlayer, exoplayer)
    }
}