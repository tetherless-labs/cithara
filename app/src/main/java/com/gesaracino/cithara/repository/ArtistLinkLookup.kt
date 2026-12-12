package com.gesaracino.cithara.repository

import com.gesaracino.cithara.subsonic.models.ArtistID3
import java.util.function.BiConsumer
import java.util.function.BooleanSupplier
import java.util.function.Consumer

/**
 * The one rule of every link to an artist (the player's artist line, the track info, the album
 * page, "Go to artist" in a song's or album's menu): which artist the page opens with. The artist
 * page needs only an [ArtistID3] with an id and a name, and reads everything else from the phone
 * by id, so a server that cannot answer must not stop the link.
 *
 * - **Offline** ([isOffline]): the server is not asked. The saved artist is used.
 * - **Online**: the server is asked.
 *   - It sends the artist: that one.
 *   - It says the artist is gone (error 70, or an "ok" answer with no artist): [AssetLookup.notFound],
 *     and the saved artist is not used, so a stale copy never contradicts the server.
 *   - No usable answer (unreachable, timeout, another error): the saved artist is used.
 * - **The saved artist** is the stored one; without it, a minimal artist (id and name) when the
 *   caller knows the name, which opens a page that follows the section rule ("Offline", "Couldn't
 *   update"); otherwise [AssetLookup.unreachable], the only case in which the caller shows its
 *   error message.
 *
 * Exactly one outcome is delivered, on the thread the collaborators answer on (the main thread in
 * the app). It touches no Android API: the collaborators are injected, so it runs on the JVM.
 *
 * @param askServer asks the server for the artist and delivers the classified answer.
 * @param readSaved delivers the saved artist of the active server, or null.
 */
class ArtistLinkLookup(
    private val isOffline: BooleanSupplier,
    private val askServer: BiConsumer<String, Consumer<AssetLookup<ArtistID3>>>,
    private val readSaved: BiConsumer<String, Consumer<ArtistID3?>>,
) {
    /** [name] is the artist's name when the caller knows it (the song, the album or the player's line). */
    fun lookup(id: String?, name: String?, deliver: Consumer<AssetLookup<ArtistID3>>) {
        // Nothing to ask for and nothing to open.
        if (id.isNullOrBlank()) {
            deliver.accept(AssetLookup.unreachable())
            return
        }
        if (isOffline.asBoolean) {
            fromSaved(id, name, deliver)
            return
        }
        askServer.accept(id, Consumer { answer ->
            if (answer.status == AssetLookup.Status.UNREACHABLE) fromSaved(id, name, deliver) else deliver.accept(answer)
        })
    }

    private fun fromSaved(id: String, name: String?, deliver: Consumer<AssetLookup<ArtistID3>>) {
        var delivered = false
        val onSaved = Consumer<ArtistID3?> { saved ->
            if (delivered) return@Consumer
            delivered = true
            deliver.accept(
                when {
                    saved != null -> AssetLookup.found(saved)
                    !name.isNullOrBlank() -> AssetLookup.found(ArtistID3(id = id, name = name))
                    else -> AssetLookup.unreachable()
                },
            )
        }
        try {
            readSaved.accept(id, onSaved)
        } catch (e: RuntimeException) {
            // The library is not ready: as if nothing were saved.
            onSaved.accept(null)
        }
    }
}
