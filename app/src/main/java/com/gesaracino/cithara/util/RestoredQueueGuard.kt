package com.gesaracino.cithara.util

/**
 * Whether the player holds a queue the service restored at launch and nobody has asked to play it yet (OUX-3.04).
 * The restore prepares the player so it is ready to resume; a stream that cannot load then fails before the user did
 * anything, and the screens must not show "Couldn't play" for a song nobody pressed Play on. The service marks the
 * restore ([onRestored]) and the first play request ([onPlayRequested]); the screens' status tracker ignores errors
 * in between. One process, the service's and the screens' share it.
 */
object RestoredQueueGuard {
    @Volatile
    private var awaiting = false

    /** The service restored the saved queue and prepared the player, with nothing played yet. */
    @JvmStatic
    fun onRestored() {
        awaiting = true
    }

    /** Someone asked the player to play (the screens, a headset button, the car). */
    @JvmStatic
    fun onPlayRequested() {
        awaiting = false
    }

    /** True from a restore until the first play request. */
    @JvmStatic
    fun isAwaitingFirstPlay(): Boolean = awaiting
}
