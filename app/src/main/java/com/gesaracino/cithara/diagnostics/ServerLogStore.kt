package com.gesaracino.cithara.diagnostics

import com.google.gson.JsonObject
import com.google.gson.JsonParser

/** One request to the server that went wrong, as it is recorded. */
data class ServerEvent(
    /** When it happened (wall clock, ms). */
    val at: Long,
    /** The active server's id, or null when none is stored. */
    val serverId: String?,
    /** The address label of the request: "-" (the server has one address). */
    val address: String,
    /** The request's name, such as `getAlbum`, `stream` or `getCoverArt`. */
    val request: String,
    /** What went wrong, such as "HTTP 502 Bad Gateway" or "Subsonic error 70: Album not found". */
    val result: String,
    /** How long the request took until it failed. */
    val tookMs: Long,
)

/** A line of the server log: one event, or the same event repeated [count] times from [firstAt] to [lastAt]. */
data class ServerLogEntry(
    val firstAt: Long,
    val lastAt: Long,
    val serverId: String?,
    val address: String,
    val request: String,
    val result: String,
    /** How long the latest of the repeats took. */
    val tookMs: Long,
    val count: Int,
)

/**
 * The entries of the server log, oldest first, in memory. Pure: the caller gives the time, loads
 * and saves. The same event (server, address, request and result) within [mergeWindowMs] of the
 * last time it happened adds to that entry instead of making a new one, so a server that is down
 * for an hour, with every cover failing, makes a few entries instead of filling the log. Entries
 * whose last repeat is older than [retentionMs] are dropped, and above [maxEntries] the oldest go.
 */
class ServerLogStore(
    private val maxEntries: Int = MAX_ENTRIES,
    private val retentionMs: Long = RETENTION_MS,
    private val mergeWindowMs: Long = MERGE_WINDOW_MS,
) {
    private val entries = ArrayList<ServerLogEntry>()

    /** Adds [event], merged into a recent entry for the same event when there is one. Returns that entry. */
    @Synchronized
    fun add(event: ServerEvent): ServerLogEntry {
        for (i in entries.indices.reversed()) {
            val entry = entries[i]
            if (entry.lastAt < event.at - mergeWindowMs) continue
            if (entry.serverId == event.serverId && entry.address == event.address
                && entry.request == event.request && entry.result == event.result
            ) {
                val merged = entry.copy(lastAt = maxOf(entry.lastAt, event.at), tookMs = event.tookMs, count = entry.count + 1)
                entries[i] = merged
                return merged
            }
        }
        val entry = ServerLogEntry(event.at, event.at, event.serverId, event.address, event.request, event.result, event.tookMs, 1)
        entries.add(entry)
        trim(event.at)
        return entry
    }

    /** Drops what is past the retention or above the limit. Returns whether anything was dropped. */
    @Synchronized
    fun trim(now: Long): Boolean {
        val before = entries.size
        entries.removeAll { it.lastAt < now - retentionMs }
        while (entries.size > maxEntries) entries.removeAt(0)
        return entries.size != before
    }

    /** A copy of the entries, oldest first. */
    @Synchronized
    fun snapshot(): List<ServerLogEntry> = ArrayList(entries)

    @Synchronized
    fun size(): Int = entries.size

    @Synchronized
    fun clear() = entries.clear()

    /** Replaces the entries with [loaded] (from the file), sorted oldest first. */
    @Synchronized
    fun replaceAll(loaded: List<ServerLogEntry>) {
        entries.clear()
        entries.addAll(loaded.sortedBy { it.firstAt })
    }

    /** Constants and the file format: one JSON object per line. */
    companion object {
        const val MAX_ENTRIES = 1000
        const val RETENTION_MS = 7L * 24 * 60 * 60 * 1000
        const val MERGE_WINDOW_MS = 60_000L

        @JvmStatic
        fun encode(entry: ServerLogEntry): String = JsonObject().apply {
            addProperty("first", entry.firstAt)
            addProperty("last", entry.lastAt)
            entry.serverId?.let { addProperty("server", it) }
            addProperty("address", entry.address)
            addProperty("request", entry.request)
            addProperty("result", entry.result)
            addProperty("took", entry.tookMs)
            addProperty("count", entry.count)
        }.toString()

        /** The entry on [line], or null when the line is not one (a cut-off write, an older format). */
        @JvmStatic
        fun decode(line: String): ServerLogEntry? = try {
            val o = JsonParser.parseString(line).asJsonObject
            ServerLogEntry(
                firstAt = o.get("first").asLong,
                lastAt = o.get("last").asLong,
                serverId = o.get("server")?.takeUnless { it.isJsonNull }?.asString,
                address = o.get("address").asString,
                request = o.get("request").asString,
                result = o.get("result").asString,
                tookMs = o.get("took").asLong,
                count = o.get("count").asInt.coerceAtLeast(1),
            )
        } catch (e: RuntimeException) {
            null
        }
    }
}
