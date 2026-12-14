package com.gesaracino.cithara.repository

import java.util.function.BiConsumer
import java.util.function.BooleanSupplier
import java.util.function.Consumer

/**
 * The rule of a link to a song, a playlist or an album that the server may not be able to answer,
 * the same one [ArtistLinkLookup] applies to artists:
 *
 * - **Offline** ([isOffline]): the server is not asked. The saved item is used.
 * - **Online**: the server is asked.
 *   - It sends the item: that one.
 *   - It says the item is gone ([AssetLookup.Status.NOT_FOUND]): delivered as is, and the saved
 *     copy is not used, so a stale copy never contradicts the server.
 *   - No usable answer ([AssetLookup.Status.UNREACHABLE]): the saved item is used.
 * - Without a saved item the outcome is [AssetLookup.unreachable], the only case in which the
 *   caller shows its error message.
 *
 * Exactly one outcome is delivered, on the thread the collaborators answer on (the main thread in
 * the app). It touches no Android API: the collaborators are injected, so it runs on the JVM.
 *
 * @param askServer asks the server for the item and delivers the classified answer.
 * @param readSaved delivers the saved item of the active server, or null.
 */
class SavedLinkLookup<T : Any>(
    private val isOffline: BooleanSupplier,
    private val askServer: BiConsumer<String, Consumer<AssetLookup<T>>>,
    private val readSaved: BiConsumer<String, Consumer<T?>>,
) {
    fun lookup(id: String?, deliver: Consumer<AssetLookup<T>>) {
        // Nothing to ask for and nothing to open.
        if (id.isNullOrBlank()) {
            deliver.accept(AssetLookup.unreachable())
            return
        }
        if (isOffline.asBoolean) {
            fromSaved(id, deliver)
            return
        }
        askServer.accept(id, Consumer { answer ->
            if (answer.status == AssetLookup.Status.UNREACHABLE) fromSaved(id, deliver) else deliver.accept(answer)
        })
    }

    private fun fromSaved(id: String, deliver: Consumer<AssetLookup<T>>) {
        var delivered = false
        val onSaved = Consumer<T?> { saved ->
            if (delivered) return@Consumer
            delivered = true
            deliver.accept(if (saved != null) AssetLookup.found(saved) else AssetLookup.unreachable())
        }
        try {
            readSaved.accept(id, onSaved)
        } catch (e: RuntimeException) {
            // The library is not ready: as if nothing were saved.
            onSaved.accept(null)
        }
    }
}
