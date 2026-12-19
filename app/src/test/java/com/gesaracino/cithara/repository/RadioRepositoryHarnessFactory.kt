package com.gesaracino.cithara.repository

import com.gesaracino.cithara.library.sync.ServerChangeCounter
import com.gesaracino.cithara.model.InternetRadioStationCache
import com.gesaracino.cithara.subsonic.capability.OperationCapabilities
import com.gesaracino.cithara.subsonic.profile.ServerProfileStore
import java.util.function.Consumer
import java.util.function.Supplier

/**
 * Test-only door to [RadioRepository]'s package-private `@VisibleForTesting` constructor, whose `CacheWriter` and
 * `DurableSubmitter` types are visible only from this package. The real-server harness
 * (`servertest.support.RadioOutboxHarness`) lives in another package and builds the repository through it. Nothing
 * here is production code and no production class is changed.
 */
object RadioRepositoryHarnessFactory {

    /** What the repository's `DurableSubmitter` is: the save of one station intent, reported through [done]. */
    fun interface Submitter {
        fun submit(server: String, epoch: Long, action: String, id: String?, name: String?, stream: String?, homepage: String?, done: Consumer<Boolean>)
    }

    /** What the repository's `CacheWriter` is: the replacement of the cached stations of one server. */
    fun interface CacheReplacer {
        fun replace(serverId: String, stations: List<InternetRadioStationCache>)
    }

    fun create(
        capabilities: OperationCapabilities,
        profiles: ServerProfileStore,
        activeServerId: () -> String,
        changes: ServerChangeCounter,
        cache: CacheReplacer,
        submitter: Submitter,
        revision: com.gesaracino.cithara.library.radio.RadioRevision = com.gesaracino.cithara.library.radio.RadioRevision(),
    ): RadioRepository = RadioRepository(
        capabilities,
        profiles,
        Supplier { activeServerId() },
        changes,
        { serverId, stations -> cache.replace(serverId, stations) },
        { server, epoch, action, id, name, stream, homepage, done ->
            submitter.submit(server, epoch, action, id, name, stream, homepage, done)
        },
        revision,
    )
}
