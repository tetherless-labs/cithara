package com.gesaracino.cithara.library.sync

import androidx.work.NetworkType
import com.gesaracino.cithara.library.remote.RemoteError
import org.junit.Assert.assertEquals
import org.junit.Test

class CatchUpRouterTest {
    private val calls = mutableListOf<String>()
    private var active: String? = "s1"
    private var type: NetworkType? = NetworkType.CONNECTED

    private fun router(killSwitch: Boolean = true) = CatchUpRouter(
        activeServerId = { active },
        networkType = { type },
        requestCatchUp = { serverId, networkType -> calls += "catchUp($serverId,${networkType.name})" },
        requestFavoriteFlush = { calls += "favoriteFlush" },
        requestPlayFlush = { calls += "playFlush" },
        killSwitch = killSwitch,
    )

    private fun key(resource: SyncResource, serverId: String = "s1") = SyncKey(serverId, resource, "all")

    @Test
    fun theOutboxKeyRequestsTheFavoriteFlush() {
        router().onRetryableFailure(key(SyncResource.FAVORITE_OUTBOX), RemoteError.Network)
        assertEquals(listOf("favoriteFlush"), calls)
    }

    @Test
    fun theOutboxKeyIgnoresTheBackgroundRefreshSwitchAndTheActiveServer() {
        type = null
        active = null
        router().onRetryableFailure(key(SyncResource.FAVORITE_OUTBOX, "other"), RemoteError.Http(503))
        assertEquals(listOf("favoriteFlush"), calls)
    }

    @Test
    fun thePlayOutboxKeyRequestsThePlayFlushAndNotTheFavoriteFlushOrACatchUp() {
        router().onRetryableFailure(key(SyncResource.PLAY_OUTBOX), RemoteError.Network)
        assertEquals(listOf("playFlush"), calls)
    }

    @Test
    fun thePlayOutboxKeyIgnoresTheBackgroundRefreshSwitchAndTheActiveServer() {
        type = null
        active = null
        router().onRetryableFailure(key(SyncResource.PLAY_OUTBOX, "other"), RemoteError.Http(503))
        assertEquals(listOf("playFlush"), calls)
    }

    @Test
    fun anotherKeyOfTheActiveServerRequestsACatchUp() {
        type = NetworkType.UNMETERED
        router().onRetryableFailure(key(SyncResource.ALBUM_CATALOGUE), RemoteError.Network)
        router().onRetryableFailure(key(SyncResource.STARRED), RemoteError.NotNetworkFresh)
        assertEquals(listOf("catchUp(s1,UNMETERED)", "catchUp(s1,UNMETERED)"), calls)
    }

    @Test
    fun aBookmarkReadFailureQueuesNothing() {
        router().onRetryableFailure(key(SyncResource.BOOKMARKS), RemoteError.Network)
        router().onRetryableFailure(key(SyncResource.BOOKMARKS), RemoteError.Http(503))
        assertEquals(emptyList<String>(), calls)
    }

    @Test
    fun aKeyOfAnInactiveServerDoesNothing() {
        router().onRetryableFailure(key(SyncResource.ALBUM_CATALOGUE, "s2"), RemoteError.Network)
        assertEquals(emptyList<String>(), calls)
    }

    @Test
    fun noActiveServerDoesNothing() {
        active = null
        router().onRetryableFailure(key(SyncResource.ARTIST_INDEX), RemoteError.Network)
        assertEquals(emptyList<String>(), calls)
    }

    @Test
    fun aNullNetworkTypeDoesNothing() {
        type = null
        router().onRetryableFailure(key(SyncResource.ARTIST_INDEX), RemoteError.Network)
        assertEquals(emptyList<String>(), calls)
    }

    @Test
    fun theKillSwitchOffDoesNothingAtAll() {
        val off = router(killSwitch = false)
        off.onRetryableFailure(key(SyncResource.ALBUM_CATALOGUE), RemoteError.Network)
        off.onRetryableFailure(key(SyncResource.FAVORITE_OUTBOX), RemoteError.Network)
        off.onRetryableFailure(key(SyncResource.PLAY_OUTBOX), RemoteError.Network)
        assertEquals(emptyList<String>(), calls)
    }

    @Test
    fun theStateIsReadWhenTheFailureHappens() {
        val router = router()
        type = null
        router.onRetryableFailure(key(SyncResource.ALBUM_LIST), RemoteError.Network)
        type = NetworkType.CONNECTED
        active = "s2"
        router.onRetryableFailure(key(SyncResource.ALBUM_LIST, "s2"), RemoteError.Network)
        assertEquals(listOf("catchUp(s2,CONNECTED)"), calls)
    }
}
