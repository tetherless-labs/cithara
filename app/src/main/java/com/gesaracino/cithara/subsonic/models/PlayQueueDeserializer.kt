package com.gesaracino.cithara.subsonic.models

import com.google.gson.JsonDeserializationContext
import com.google.gson.JsonDeserializer
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.reflect.TypeToken
import java.lang.reflect.Type
import java.util.Date

/**
 * Reads the `playQueue` member leniently (PLAYLIST-003, F-07, FU-47, SUB-QUEUE-001):
 * - `"playQueue": []` (Nextcloud Music before any save), `{}` and any other shape that is not an
 *   object with members mean "no queue": the result is null, not an exception that fails the whole
 *   answer. A missing member never reaches this class (Gson leaves the field null).
 * - `position` may be a number or a string (some servers send `"1000"`); a value that is not a
 *   number reads as no position.
 * - `entry` may be an array or, like Navidrome's single bookmark, one object.
 *
 * It is attached to [PlayQueue] with `@JsonAdapter`, so every Gson that reads the class is
 * tolerant, whichever builder made it (the app's, a test's).
 */
class PlayQueueDeserializer : JsonDeserializer<PlayQueue> {
    override fun deserialize(json: JsonElement, typeOfT: Type, context: JsonDeserializationContext): PlayQueue? {
        if (!json.isJsonObject) return null
        val obj = json.asJsonObject
        if (obj.size() == 0) return null

        val queue = PlayQueue()
        queue.current = text(obj, "current")
        queue.position = number(obj, "position")
        queue.username = text(obj, "username")
        queue.changedBy = text(obj, "changedBy")
        queue.changed = obj.get("changed")?.takeUnless { it.isJsonNull }
            ?.let { context.deserialize<Date?>(it, Date::class.java) }
        queue.entries = entries(obj.get("entry"), context)
        return queue
    }

    private fun text(obj: JsonObject, name: String): String? {
        val value = obj.get(name) ?: return null
        return if (value.isJsonPrimitive) value.asString else null
    }

    private fun number(obj: JsonObject, name: String): Long? {
        val value = obj.get(name)
        if (value == null || !value.isJsonPrimitive) return null
        return try {
            val primitive = value.asJsonPrimitive
            if (primitive.isNumber) primitive.asLong else primitive.asString.trim().toDouble().toLong()
        } catch (_: NumberFormatException) {
            null
        }
    }

    private fun entries(entry: JsonElement?, context: JsonDeserializationContext): List<Child>? = when {
        entry == null || entry.isJsonNull -> null
        entry.isJsonArray -> context.deserialize(entry, object : TypeToken<List<Child>>() {}.type)
        entry.isJsonObject -> listOf(context.deserialize<Child>(entry, Child::class.java))
        else -> null
    }
}
