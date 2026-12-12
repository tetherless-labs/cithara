package com.gesaracino.cithara.library.favorites

import com.gesaracino.cithara.interfaces.StarCallback

/**
 * Sends one star or unstar to the server in use. Exactly one of the three ids is set. The result
 * comes back through [StarCallback]: `onSuccess`, `onRefused` (the server answered and said no) or
 * `onError` (retry later). A request whose decision was superseded in the meantime may call none of
 * them.
 *
 * `FavoriteRepository` is the production implementation, so `FavoriteRegistry` sees every request
 * exactly as it did when `HomeViewModel` replayed the queue. The interface only exists so the
 * outbox can be tested on the JVM.
 */
interface FavoriteSender {
    fun star(id: String?, albumId: String?, artistId: String?, starCallback: StarCallback)

    fun unstar(id: String?, albumId: String?, artistId: String?, starCallback: StarCallback)
}
