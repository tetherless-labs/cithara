package com.gesaracino.cithara.ui.feedback

import androidx.lifecycle.ViewModel
import com.gesaracino.cithara.ui.queue.QueueConflictAnnouncer
import com.gesaracino.cithara.util.Preferences

/** Where the keys of announced changes survive a restart of the activity or of the process. */
interface ShownKeyStore {
    /** The keys, oldest first. */
    fun load(): List<String>

    fun save(keys: List<String>)
}

/** The store of the running app: [Preferences.SHOWN_ATTENTION_KEYS]. */
object PreferencesShownKeyStore : ShownKeyStore {
    override fun load(): List<String> = Preferences.getShownAttentionKeys()
    override fun save(keys: List<String>) = Preferences.setShownAttentionKeys(keys)
}

/**
 * Remembers which refusal messages were already shown, so a refused change is announced once and not on
 * every visit to its screen. The key is the row's revision (a new tap makes a new revision, so a new
 * refusal is announced again) with the state the message describes (`refused`, `auth`, `uncertain`), as
 * the same revision can move from one to another. Pure and thread safe.
 *
 * With a [store] the keys are also kept there, newest last and bounded to [limit] (the oldest are forgotten
 * first, except the keys of changes that are still open, see [setLive]), so a message shown before a rotation or a restart is not shown again: the app-wide prompts of a
 * refused rating and a queue conflict use `serverId|operationId|revision` as the key. Without one the keys
 * live in memory for the session of the owner.
 */
class ShownRefusals @JvmOverloads constructor(
    private val store: ShownKeyStore? = null,
    private val limit: Int = DURABLE_LIMIT,
) {
    private val shown = LinkedHashSet<String>().also { keys -> store?.load()?.let(keys::addAll) }

    /** True the first time this [revision] and [state] are asked about, false after. */
    @Synchronized
    fun firstTime(revision: String, state: String): Boolean = firstTime("$revision:$state")

    /** True the first time this [key] is asked about, false after (also after a restart, with a store). */
    @Synchronized
    fun firstTime(key: String): Boolean = markShown(key)

    /** Whether [key] was marked, in this session or (with a store) before. */
    @Synchronized
    fun isShown(key: String): Boolean = key in shown

    /** Marks [key] as shown, and stores it; true when it was not marked before. */
    @Synchronized
    fun markShown(key: String): Boolean {
        if (!shown.add(key)) return false
        if (store != null) {
            // Only keys whose change is gone are forgotten for the bound: a key of a refusal that is still open is
            // kept (it would be announced again), so the store holds at most [limit] others plus the open ones.
            val open = liveKeys.values.flatMapTo(HashSet()) { it }
            val iterator = shown.iterator()
            var excess = shown.count { it !in open } - limit
            while (excess > 0 && iterator.hasNext()) {
                if (iterator.next() !in open) { iterator.remove(); excess-- }
            }
            store.save(shown.toList())
        }
        return true
    }

    private val liveKeys = HashMap<String, Set<String>>()

    /**
     * The keys of the changes of one [owner] that are still open (their rows exist): they are not forgotten to keep the
     * store within its bound. An owner reports again whenever its changes change; an empty set releases its keys.
     */
    @Synchronized
    fun setLive(owner: String, keys: Set<String>) {
        if (keys.isEmpty()) liveKeys.remove(owner) else liveKeys[owner] = keys
    }

    /** Takes [key] back: a message marked when it appeared but replaced before it was read is due again. */
    @Synchronized
    fun forget(key: String) {
        if (shown.remove(key)) store?.save(shown.toList())
    }

    companion object {
        /** How many announced keys are kept on the phone. */
        const val DURABLE_LIMIT = 50
    }
}

/**
 * Holds [ShownRefusals] for the session of the activity that owns it (a ViewModel of the activity), so it
 * outlives the screens that show refusals. [durable] is the one of the app-wide prompts, which also keeps its keys in
 * the preferences (OUX-3.09).
 */
class RefusalMessagesViewModel : ViewModel() {
    val shown = ShownRefusals()
    val durable: ShownRefusals by lazy { ShownRefusals(PreferencesShownKeyStore) }

    /** The one prompt of a queue conflict; it lives as long as the activity, so a rotation does not announce the same conflict again. */
    val queueConflicts: QueueConflictAnnouncer by lazy { QueueConflictAnnouncer(durable) }
}
